package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.organization.Store;
import com.tpverp.backend.party.CustomerRepository;
import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import com.tpverp.backend.security.domain.UserAccount;
import com.tpverp.backend.security.sales.SaleOperationSecurityService;
import com.tpverp.backend.terminal.CardTerminalConfigurationReader;
import com.tpverp.backend.terminal.CurrentTerminal;
import com.tpverp.backend.terminal.PaymentTerminalOperationService;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(FlywayPostgreSqlConfiguration.class)
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_USER", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_PASSWORD", matches = ".+")
class CustomerPendingSaleReplayPostgreSqlTest {

    private static final String URL = System.getenv("TPV_ERP_TEST_DB_URL");
    private static final String USER = System.getenv("TPV_ERP_TEST_DB_USER");
    private static final String PASSWORD = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
    private static final String SCHEMA = "pending_replay_"
            + UUID.randomUUID().toString().replace("-", "");

    static {
        execute("create schema " + SCHEMA);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL
                + (URL.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA + ",public");
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
        registry.add("spring.jpa.open-in-view", () -> false);
    }

    @AfterAll
    static void cleanup() {
        execute("drop schema if exists " + SCHEMA + " cascade");
    }

    @Autowired private CommercialDocumentRepository documents;
    @Autowired private CustomerPendingSaleCheckoutRepository checkouts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @ParameterizedTest
    @CsvSource({
            "ALBARAN_VENTA,false", "FACTURA_VENTA,false",
            "ALBARAN_VENTA,true", "FACTURA_VENTA,true"
    })
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void completedReplayAssemblesOutsideSessionWithoutRepeatingPaymentsOrStock(
            CommercialDocumentType type, boolean fromDraft) {
        var fixture = insertFixture(type);
        var auth = UsernamePasswordAuthenticationToken.authenticated("operator", "unused",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        var organization = mock(CurrentOrganization.class);
        var store = mock(Store.class);
        var user = mock(UserAccount.class);
        when(store.getId()).thenReturn(fixture.storeId());
        when(user.getId()).thenReturn(fixture.userId());
        when(organization.currentStore()).thenReturn(store);
        when(organization.currentUser(auth)).thenReturn(user);
        var terminal = mock(CurrentTerminal.class);
        when(terminal.terminalId(auth)).thenReturn(fixture.terminalId());

        // Exercise the real scoped reader and its repository fetch graphs; unrelated
        // mutation collaborators deliberately remain unavailable on this replay path.
        var reader = mock(DocumentService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(reader, "documents", documents);
        ReflectionTestUtils.setField(reader, "organization", organization);
        var attributions = mock(DocumentAttributionResolver.class);
        when(attributions.resolve(any())).thenAnswer(invocation -> {
            List<CommercialDocument> values = invocation.getArgument(0);
            var value = values.getFirst();
            return Map.of(value.getId(), DocumentAttributionResolver.Attribution.empty(value));
        });
        var balances = mock(DocumentMemberBalanceResolver.class);
        when(balances.resolve(any())).thenReturn(DocumentMemberBalanceResolver.Resolution.empty());
        var customers = mock(CustomerRepository.class);
        var views = new DocumentViewAssembler(customers, organization, attributions, balances);
        var reservations = mock(CustomerPendingSaleCheckoutReservation.class);
        var terminalOperations = mock(PaymentTerminalOperationService.class);
        var target = new CustomerPendingSaleService(reader, checkouts, reservations,
                terminalOperations, mock(CardTerminalConfigurationReader.class), terminal,
                organization, customers, mock(AuditService.class), views,
                mock(SaleOperationSecurityService.class),
                mock(SaleDocumentMutationAuthorizationService.class),
                mock(SaleDocumentAuthorizationManifestService.class),
                mock(PaymentMethodRepository.class), Clock.systemUTC());
        var service = transactional(target);
        var request = new CustomerPendingSaleController.CreateRequest(
                UUID.randomUUID(), fixture.warehouseId(), type, LocalDate.of(2026, 12, 3),
                UUID.randomUUID(), LocalDate.of(2026, 12, 3), BigDecimal.ZERO,
                List.of(new DocumentRequest.LineRequest(fixture.productId(), BigDecimal.ONE,
                        "P", "Producto", null, new BigDecimal("12.10"), BigDecimal.ZERO,
                        true, "IVA", new BigDecimal("21"), null, null, null, null)),
                List.of(new CustomerPendingSaleController.PaymentItem(fixture.methodId(),
                        new BigDecimal("12.10"), true, null, null, null, null)),
                new BigDecimal("12.10"), null,
                CustomerPendingSaleController.SalesDocumentCompletionMode.CONFIRM_AND_PAY,
                null, null, null, Map.of(), fromDraft ? 0L : null);
        UUID draftId = fromDraft ? fixture.documentId() : null;
        var checkout = CustomerPendingSaleCheckout.reserve(UUID.randomUUID(), request.checkoutId(),
                fixture.terminalId(), fixture.storeId(), fixture.userId(),
                CustomerPendingSaleRequestHasher.hash(request, request.quotedTotal(), draftId),
                Instant.now());
        checkout.complete(fixture.documentId(), Instant.now());
        checkouts.saveAndFlush(checkout);
        when(reservations.find(fixture.terminalId(), request.checkoutId())).thenAnswer(
                invocation -> checkouts.findByTerminalIdAndCheckoutId(
                        fixture.terminalId(), request.checkoutId()));

        // Prove the fixture exposes the original bug when only findById is used.
        var shallow = documents.findById(fixture.documentId()).orElseThrow();
        assertThatThrownBy(() -> views.documentView(shallow))
                .isInstanceOf(LazyInitializationException.class);

        var printing = mock(CustomerReceivablePrintService.class);
        var createController = new SalesDocumentCheckoutController(service, printing, views);
        var draftController = new SalesDocumentDraftController(
                mock(SalesDocumentDraftQueryService.class), service, printing, views);
        var first = fromDraft ? draftController.checkout(draftId, request, auth)
                : createController.create(request, auth);
        var second = fromDraft ? draftController.checkout(draftId, request, auth)
                : createController.create(request, auth);

        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(second.document()).isEqualTo(first.document());
        assertThat(second.document().id()).isEqualTo(fixture.documentId());
        assertThat(second.document().tipo()).isEqualTo(type);
        assertThat(second.document().paidTotal()).isEqualByComparingTo("12.10");
        assertThat(second.document().pendingTotal()).isZero();
        assertThat(second.document().payments()).singleElement().satisfies(payment -> {
            assertThat(payment.methodId()).isEqualTo(fixture.methodId());
            assertThat(payment.methodName()).isEqualTo("EFECTIVO");
        });
        assertThat(jdbc.queryForObject("select count(*) from documento where tienda_id = ?",
                Long.class, fixture.storeId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from documento_pago where documento_id = ?",
                Long.class, fixture.documentId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select cantidad from existencia where producto_id = ? and almacen_id = ?",
                BigDecimal.class, fixture.productId(), fixture.warehouseId())).isEqualByComparingTo("9");
        verify(reader, never()).createPendingSale(any(), any(), any(), any());
        verify(reader, never()).completePendingSaleDraft(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(terminalOperations);
    }

    private CustomerPendingSaleService transactional(CustomerPendingSaleService target) {
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(transactionManager);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(interceptor);
        return (CustomerPendingSaleService) proxy.getProxy();
    }

    private Fixture insertFixture(CommercialDocumentType type) {
        var companyId = UUID.randomUUID();
        var roleId = UUID.randomUUID();
        var taxId = UUID.randomUUID();
        var familyId = UUID.randomUUID();
        var f = new Fixture(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var address = "{\"linea1\":\"a\",\"ciudad\":\"c\",\"codigoPostal\":\"35001\",\"provincia\":\"p\",\"pais\":\"ES\"}";
        jdbc.update("insert into empresa(id,tax_id,razon_social,domicilio_fiscal) values (?,'B12345674','Company',cast(? as jsonb))", companyId, address);
        jdbc.update("insert into tienda(id,empresa_id,codigo_tienda,nombre,direccion,address_normalized_hash,timezone,moneda,locale) values (?,?,'001','Store',cast(? as jsonb),'h','Atlantic/Canary','EUR','es-ES')", f.storeId(), companyId, address);
        jdbc.update("insert into rol(id,tienda_id,nombre) values (?,?,'REPLAY')", roleId, f.storeId());
        jdbc.update("insert into usuario(id,tienda_id,nombre,user_name,password_hash,rol_id) values (?,?,'REPLAY',?,'fixture-only',?)", f.userId(), f.storeId(), "qa-" + f.userId(), roleId);
        jdbc.update("insert into terminal(id,tienda_id,nombre,tipo,credential_hash) values (?,?,'T','TERMINAL_VENTA','h')", f.terminalId(), f.storeId());
        jdbc.update("insert into impuesto_tienda(id,tienda_id,porcentaje) values (?,?,21)", taxId, f.storeId());
        jdbc.update("insert into familia(id,tienda_id,nombre) values (?,?,'GENERAL')", familyId, f.storeId());
        jdbc.update("insert into almacen(id,tienda_id,nombre,predeterminado) values (?,?,'GENERAL',true)", f.warehouseId(), f.storeId());
        jdbc.update("insert into producto(id,tienda_id,familia_id,impuesto_id,nombre) values (?,?,?,?,'Producto')", f.productId(), f.storeId(), familyId, taxId);
        jdbc.update("insert into existencia(id,almacen_id,producto_id,cantidad) values (?,?,?,9)", UUID.randomUUID(), f.warehouseId(), f.productId());
        jdbc.update("insert into metodo_pago(id,empresa_id,nombre) values (?,?,'EFECTIVO')", f.methodId(), companyId);
        jdbc.update("insert into documento(id,tienda_id,almacen_id,tipo,estado,numero,fecha,creado_en,confirmado_en,creado_por,confirmado_por,base_total,impuesto_total,total) values (?,?,?,?,'PAGADO','REPLAY-1',current_date,now(),now(),?,?,10,2.10,12.10)", f.documentId(), f.storeId(), f.warehouseId(), type.name(), f.userId(), f.userId());
        jdbc.update("insert into documento_linea(id,documento_id,producto_id,posicion,cantidad,codigo,nombre,precio_unitario,descuento,impuestos_incluidos,regimen_impuesto,porcentaje_impuesto,base,impuesto,total) values (?,?,?,1,1,'P','Producto',12.10,0,true,'IVA',21,10,2.10,12.10)", UUID.randomUUID(), f.documentId(), f.productId());
        jdbc.update("insert into documento_pago(id,documento_id,metodo_pago_id,posicion,importe,principal,creado_en) values (?,?,?,1,12.10,true,now())", UUID.randomUUID(), f.documentId(), f.methodId());
        return f;
    }

    private static void execute(String sql) {
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
             var statement = connection.createStatement()) {
            PendingSalePostgreSqlFixtureGuard.requireTestDatabase(connection);
            statement.execute(sql);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Fixture(UUID storeId, UUID userId, UUID terminalId, UUID warehouseId,
            UUID productId, UUID methodId, UUID documentId) {}
}
