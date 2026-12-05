package com.tpverp.backend.party;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.tpverp.backend.organization.Company;
import com.tpverp.backend.organization.CompanyRepository;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.organization.StoreRepository;
import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import com.tpverp.backend.sync.SyncOutboxService;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The real service/JPA/code allocator/outbox transaction, using only an explicitly supplied test database. */
@DataJpaTest(showSql = false, properties = "tpv.sync.worker-enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({FlywayPostgreSqlConfiguration.class, CustomerService.class, CustomerAddressBookService.class, CustomerIdentityQueue.class, CustomerIdentityOperations.class,
        CustomerIdentityCoordinator.class, SyncOutboxService.class, PartyCodeAllocator.class,
        CustomerIdentityFlowPostgreSqlTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_USER", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_PASSWORD", matches = ".+")
class CustomerIdentityFlowPostgreSqlTest {
    private static final String URL = System.getenv("TPV_ERP_TEST_DB_URL");
    private static final String USER = System.getenv("TPV_ERP_TEST_DB_USER");
    private static final String PASSWORD = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
    private static final String SCHEMA = "customer_identity_flow_" + UUID.randomUUID().toString().replace("-", "");
    @Autowired CustomerService service;
    @Autowired CustomerIdentityQueue queue;
    @Autowired CustomerAddressBookService addressBooks;
    @Autowired CompanyRepository companies;
    @Autowired StoreRepository stores;
    @Autowired CustomerRepository customers;
    @Autowired MemberRepository members;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PartyContext context;
    @MockitoBean MemberLoyaltyService memberLoyalty;
    @MockitoBean CustomerIdentitySaasClient central;
    @MockitoSpyBean SyncOutboxService outbox;
    private Company company;
    private Store store;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA + ",public");
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
    }

    @BeforeEach
    void fixture() {
        company = companies.save(new Company("TEST-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT),
                "Synthetic company", Map.of("linea1", "Test street", "ciudad", "Las Palmas",
                        "codigoPostal", "35001", "provincia", "Las Palmas", "pais", "ES")));
        store = stores.save(PartyTestData.store(company));
        when(context.currentCompany()).thenReturn(company);
        when(context.currentStore()).thenReturn(store);
        when(central.reserve(any(), any())).thenAnswer(invocation -> {
            CustomerIdentityOperations.Operation operation = invocation.getArgument(0);
            return new CustomerIdentitySaasClient.Reservation(operation.operationId(),
                    operation.expectedCustomerId() == null ? UUID.randomUUID() : operation.expectedCustomerId(),
                    operation.expectedRevision() == null ? 1L : operation.expectedRevision() + 1L,
                    operation.documentType() == null ? null : operation.documentType().name(), operation.documentNumber());
        });
    }

    @AfterAll
    static void cleanup() throws Exception {
        if (!SCHEMA.matches("customer_identity_flow_[0-9a-f]{32}")) throw new IllegalStateException("Unexpected schema");
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD); var statement = connection.createStatement()) {
            statement.execute("drop schema if exists " + SCHEMA + " cascade");
        }
    }

    @Test
    void committedCreatePersistsCustomerLinkCodeAndExactlyOneImmutableOutboxEvent() {
        var result = service.create(command("00000001R"));
        assertThat(count("sync_outbox", "empresa_id")).isZero();
        assertThat(count("customer_identity_queue", "company_id")).isEqualTo(1);
        queue.publishPending();
        var stored = customers.findById(result.id()).orElseThrow();
        assertThat(stored.getSaasCustomerId()).isNotNull();
        assertThat(stored.getSaasIdentityRevision()).isEqualTo(1L);
        assertThat(stored.getDocumentNumber()).isEqualTo("00000001R");
        assertThat(count("cliente", "empresa_id")).isEqualTo(1);
        assertThat(count("miembro", "empresa_id")).isZero();
        assertThat(result.isMember()).isFalse();
        assertThat(count("sync_outbox", "empresa_id")).isEqualTo(1);
        assertThat(states()).containsExactly("LOCAL_COMMITTED");
        assertThat(jdbc.queryForObject("select payload->>'clientId' from sync_outbox where entidad_id=?",
                String.class, result.id())).isEqualTo(result.clientId());
        assertThat(jdbc.queryForObject("select payload->>'operationId' from sync_outbox where entidad_id=?",
                String.class, result.id())).isNotBlank();
    }

    @Test
    void createsMembersWithDistinctAutomaticCodesAndTheSameCustomerIdentityInOneTransaction() {
        doAnswer(invocation -> {
            Member member = invocation.getArgument(0);
            assertThat(member.getCustomer().getSaasCustomerId()).isNull();
            members.flush();
            assertThat(jdbc.queryForObject("select count(*) from sync_outbox where entidad_id=? and tipo_entidad='CUSTOMER_IDENTITY'",
                    Integer.class, member.getCustomer().getId())).isZero();
            return null;
        }).when(memberLoyalty).activateMember(any());
        var first = service.create(memberCommand("00000001R"));
        var second = service.create(memberCommand("00000002W"));
        queue.publishPending();

        assertThat(first.isMember()).isTrue();
        assertThat(second.isMember()).isTrue();
        assertThat(first.memberId()).isEqualTo("M-001-000001");
        assertThat(second.memberId()).isEqualTo("M-001-000002");
        assertThat(first.clientId()).isEqualTo("C-001-000001");
        assertThat(second.clientId()).isEqualTo("C-001-000002");
        assertThat(count("cliente", "empresa_id")).isEqualTo(2);
        assertThat(count("miembro", "empresa_id")).isEqualTo(2);
        assertThat(count("sync_outbox", "empresa_id")).isEqualTo(2);
        assertThat(jdbc.queryForList("select cliente_id from miembro where empresa_id=?", UUID.class, company.getId()))
                .containsExactlyInAnyOrder(first.id(), second.id());
        assertThat(jdbc.queryForList("select member_code_store_id from miembro where empresa_id=?", UUID.class, company.getId()))
                .containsOnly(store.getId());
        assertThat(jdbc.queryForList("select saas_customer_id from cliente where empresa_id=?", UUID.class, company.getId()))
                .doesNotContainNull().doesNotHaveDuplicates();
        assertThat(states()).containsExactlyInAnyOrder("LOCAL_COMMITTED", "LOCAL_COMMITTED");
    }

    @Test
    void failedMemberActivationRollsBackEntitiesCountersAndDurableQueue() {
        doAnswer(invocation -> {
            members.flush();
            assertThat(count("cliente", "empresa_id")).isEqualTo(1);
            assertThat(count("miembro", "empresa_id")).isEqualTo(1);
            assertThat(count("sync_outbox", "empresa_id")).isZero();
            throw new IllegalStateException("forced-member-activation-failure");
        }).when(memberLoyalty).activateMember(any());

        assertThatThrownBy(() -> service.create(memberCommand("00000001R")))
                .isInstanceOf(IllegalStateException.class).hasMessage("forced-member-activation-failure");

        assertThat(count("cliente", "empresa_id")).isZero();
        assertThat(count("miembro", "empresa_id")).isZero();
        assertThat(count("sync_outbox", "empresa_id")).isZero();
        assertThat(jdbc.queryForObject("select count(*) from party_code_counter where scope_id=?", Integer.class, store.getId())).isZero();
        assertThat(states()).isEmpty();
        assertThat(count("customer_identity_queue", "company_id")).isZero();
    }

    @Test
    void backgroundPublicationFailurePreservesLocalMasterAndPendingQueue() {
        var created = service.create(memberCommand(null));
        doThrow(new IllegalStateException("forced-outbox-failure")).when(outbox).enqueue(any());
        queue.publishPending();
        assertThat(count("cliente", "empresa_id")).isEqualTo(1);
        assertThat(count("miembro", "empresa_id")).isEqualTo(1);
        assertThat(count("sync_outbox", "empresa_id")).isZero();
        assertThat(count("customer_identity_queue", "company_id")).isEqualTo(1);
        assertThat(customers.findById(created.id()).orElseThrow().getSaasCustomerId()).isNull();
        assertThat(states()).containsExactly("CANCEL_PENDING");
        reset(outbox);
    }

    @Test
    void explicitRegistrationConsumesThePendingPublicationForTheSameLocalCustomer() {
        var created = service.create(command("00000001R"));
        service.registerIdentity(created.id());
        queue.publishPending();
        assertThat(count("customer_identity_queue", "company_id")).isZero();
        assertThat(count("sync_outbox", "empresa_id")).isEqualTo(1);
        assertThat(states()).containsExactly("LOCAL_COMMITTED");
    }

    @Test
    void explicitAssociationFailureRetainsLocalMasterAndDurableCancellation() {
        var created = service.create(command("00000001R"));
        doThrow(new IllegalStateException("forced-outbox-failure")).when(outbox).enqueue(any());
        assertThatThrownBy(() -> service.registerIdentity(created.id()))
                .isInstanceOf(IllegalStateException.class).hasMessage("forced-outbox-failure");
        assertThat(count("cliente", "empresa_id")).isEqualTo(1);
        assertThat(count("sync_outbox", "empresa_id")).isZero();
        assertThat(states()).containsExactly("CANCEL_PENDING");
        assertThat(count("customer_identity_queue", "company_id")).isEqualTo(1);
        assertThat(customers.findById(created.id()).orElseThrow().getSaasCustomerId()).isNull();
        reset(outbox);
    }

    @Test
    void addressCollectionRoundTripsAndPendingOutboxSharesTheCustomerTransaction() {
        var first = new CustomerAddressEntry(UUID.randomUUID(), new CustomerAddressEntry.Address("First", "35001", "City", "Province", "ES"), "111", null, "Notes one");
        var second = new CustomerAddressEntry(UUID.randomUUID(), new CustomerAddressEntry.Address("Second", "35002", "City", "Province", "ES"), "222", null, "Notes two");
        var created = service.create(addressCommand(List.of(first, second), null));
        queue.publishPending();
        created = service.get(created.id());
        var stored = customers.findById(created.id()).orElseThrow();
        assertThat(stored.getAddresses()).containsExactly(first, second);
        assertThat(stored.getPhone()).isEqualTo("111");
        assertThat(created.addressSyncStatus()).isEqualTo("PENDING");
        when(central.addressSnapshot(company.getId(), store.getId(), created.id(), stored.getSaasCustomerId(), null))
                .thenReturn(new CustomerAddressBookService.Snapshot(stored.getSaasCustomerId(), 1L, List.of(first, second), null, null));
        addressBooks.refresh(created.id(), false, null);
        var current = service.get(created.id());
        assertThat(current.addressBookRevision()).isEqualTo(1L);
        var edited = service.update(created.id(), addressCommand(List.of(second, first), current.version()));
        assertThat(edited.phone()).isEqualTo("222");
        assertThat(edited.addressSyncStatus()).isEqualTo("PENDING");
        assertThat(edited.version()).isGreaterThan(current.version());
        assertThat(jdbc.queryForObject("select count(*) from sync_outbox where entidad_id=? and tipo_entidad='CUSTOMER_ADDRESSES'",
                Integer.class, created.id())).isEqualTo(1);
        assertThat(customers.findById(created.id()).orElseThrow().getAddresses()).containsExactly(second, first);
    }

    private static CustomerService.CustomerCommand addressCommand(List<CustomerAddressEntry> entries, Long version) {
        return new CustomerService.CustomerCommand("Synthetic customer", DocumentType.DNI, "00000001R", null,
                null, null, null, BigDecimal.ZERO, false, null, null, null, false, null,
                false, null, false, null, null, null, entries, version);
    }

    @Test
    void batchPersistsDistinctOptionalIdentitiesDespiteUnavailableCentral() {
        doThrow(CustomerIdentityException.unavailable()).when(central).reserve(any(), any());
        var created = service.createBatch(List.of(command(null), command(" -- "), command("00000001A")));
        assertThat(created).hasSize(3);
        assertThat(created).extracting(CustomerService.CustomerView::id).doesNotHaveDuplicates();
        queue.publishPending();
        assertThat(count("cliente", "empresa_id")).isEqualTo(3);
        assertThat(count("sync_outbox", "empresa_id")).isZero();
        assertThat(count("customer_identity_queue", "company_id")).isEqualTo(3);
        assertThat(states()).containsExactly("CANCEL_PENDING");
    }

    @Test
    void updatingIdentityPreservesTheSameLocalCustomerAndAddsAnOutboxEventWithTheNextRevision() {
        var result = service.create(command("00000001R"));
        queue.publishPending();
        var oldCentralId = customers.findById(result.id()).orElseThrow().getSaasCustomerId();
        var updated = service.update(result.id(), command("00000002W"));
        assertThat(count("sync_outbox", "empresa_id")).isEqualTo(1);
        queue.publishPending();
        var stored = customers.findById(result.id()).orElseThrow();
        assertThat(updated.id()).isEqualTo(result.id());
        assertThat(stored.getSaasCustomerId()).isEqualTo(oldCentralId);
        assertThat(stored.getSaasIdentityRevision()).isEqualTo(2L);
        assertThat(stored.getDocumentNumber()).isEqualTo("00000002W");
        assertThat(count("cliente", "empresa_id")).isEqualTo(1);
        assertThat(count("sync_outbox", "empresa_id")).isEqualTo(2);
        assertThat(states()).containsExactlyInAnyOrder("LOCAL_COMMITTED", "LOCAL_COMMITTED");
    }

    @Test
    void anEditDuringPublicationKeepsItsOwnQueueItemAndDoesNotMutateThePreparedOutbox() throws Exception {
        var created = service.create(command("00000001A"));
        var reserved = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            CustomerIdentityOperations.Operation operation = invocation.getArgument(0);
            reserved.countDown();
            if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            return new CustomerIdentitySaasClient.Reservation(operation.operationId(), UUID.randomUUID(), 1L,
                    operation.documentType().name(), operation.documentNumber());
        }).when(central).reserve(any(), any());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var publishing = executor.submit(queue::publishPending);
            assertThat(reserved.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var editing = executor.submit(() -> service.update(created.id(), new CustomerService.CustomerCommand(
                    "Edited locally", DocumentType.DNI, "00000002A", null, null, null, null, BigDecimal.ZERO, false, null)));
            assertThatThrownBy(() -> editing.get(150, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            release.countDown();
            publishing.get(10, java.util.concurrent.TimeUnit.SECONDS);
            editing.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(count("customer_identity_queue", "company_id")).isEqualTo(1);
            assertThat(count("sync_outbox", "empresa_id")).isEqualTo(1);
            assertThat(jdbc.queryForObject("select payload->>'fiscalName' from sync_outbox where entidad_id=?",
                    String.class, created.id())).isEqualTo("Synthetic customer");
            var current = customers.findById(created.id()).orElseThrow();
            assertThat(current.getDocumentNumber()).isEqualTo("00000002A");
            assertThat(current.getClientId()).isEqualTo(created.clientId());
            assertThat(current.getSaasIdentityRevision()).isEqualTo(1L);
        } finally {
            release.countDown();
            executor.shutdownNow();
            executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private int count(String table, String companyColumn) {
        return jdbc.queryForObject("select count(*) from " + table + " where " + companyColumn + "=?", Integer.class, company.getId());
    }
    private List<String> states() {
        return jdbc.queryForList("select state from customer_identity_operation where company_id=?", String.class, company.getId());
    }
    private static CustomerService.CustomerCommand command(String number) {
        return new CustomerService.CustomerCommand("Synthetic customer", DocumentType.DNI, number, null,
                null, null, null, BigDecimal.ZERO, false, null);
    }
    private static CustomerService.CustomerCommand memberCommand(String number) {
        return new CustomerService.CustomerCommand("Synthetic member", DocumentType.DNI, number, null,
                null, null, null, BigDecimal.ZERO, true, null);
    }
    @TestConfiguration
    static class Configuration { @Bean Clock clock() { return Clock.systemUTC(); } }
}
