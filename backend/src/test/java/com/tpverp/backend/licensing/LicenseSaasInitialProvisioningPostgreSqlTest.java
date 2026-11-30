package com.tpverp.backend.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tpverp.backend.audit.AuditResult;
import com.tpverp.backend.audit.AuditService;
import com.tpverp.backend.installation.CommercialBootstrapService;
import com.tpverp.backend.installation.InitialAdminPasswordState;
import com.tpverp.backend.installation.Installation;
import com.tpverp.backend.installation.InstallationRepository;
import com.tpverp.backend.licensing.application.CommercialProfile;
import com.tpverp.backend.licensing.application.TaxRegime;
import com.tpverp.backend.licensing.application.TaxpayerType;
import com.tpverp.backend.organization.CurrentOrganization;
import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import jakarta.persistence.EntityManager;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Real JPA and JDBC provisioning; only external SaaS, secrets and audit are test fixtures. */
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({FlywayPostgreSqlConfiguration.class, LicenseSaasLinkService.class,
        CommercialBootstrapService.class, LicenseSaasCacheAuthenticator.class,
        LicenseSaasInitialProvisioningPostgreSqlTest.Configuration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_USER", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_PASSWORD", matches = ".+")
class LicenseSaasInitialProvisioningPostgreSqlTest {
    private static final String URL = System.getenv("TPV_ERP_TEST_DB_URL");
    private static final String USER = System.getenv("TPV_ERP_TEST_DB_USER");
    private static final String PASSWORD = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
    private static final String SCHEMA = "license_initial_jpa_jdbc_"
            + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    @Autowired LicenseSaasLinkService service;
    @Autowired InstallationRepository installations;
    @Autowired EntityManager entities;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean CurrentOrganization organization;
    @MockitoBean LicenseSaasLinkClient client;
    @MockitoBean LicenseSaasCredentialStore credentials;
    @MockitoBean PasswordEncoder passwordEncoder;
    @MockitoBean AuditService audit;
    @MockitoBean InitialAdminPasswordState initialAdmin;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL + (URL.contains("?") ? "&" : "?")
                + "currentSchema=" + SCHEMA + ",public");
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
    }

    @BeforeEach
    void fixture() {
        if (installations.count() == 0) {
            installations.saveAndFlush(new Installation("INST-LAB", "test-only-public-key", NOW));
        }
        assertBusinessDatabaseEmpty();
        when(initialAdmin.isRequired()).thenReturn(true);
        when(credentials.getOrCreateLinkRecoveryToken()).thenReturn("test-only-recovery");
        when(credentials.readToken()).thenReturn(Optional.of("test-only-installation-token"));
        when(passwordEncoder.encode(any())).thenReturn("test-only-password-hash");
        when(client.link(any(), eq("test-only-recovery"))).thenAnswer(invocation -> {
            LicenseSaasLinkRequest request = invocation.getArgument(0);
            assertThat(request.storeId()).isNull();
            assertThat(request.storeCode()).isNull();
            return response();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void firstProvisioningMakesJpaRowsVisibleToJdbcWithoutCommitting(boolean initialRoute) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var result = provision(initialRoute);
            entities.flush();
            assertProvisioned(result);
            // A separate PostgreSQL connection must not see the flushed rows before commit.
            assertThat(independentCompanyCount()).isZero();
            verify(credentials, never()).clearLinkRecoveryToken();
            status.setRollbackOnly();
        });
        assertBusinessDatabaseEmpty();
        verify(credentials, never()).clearLinkRecoveryToken();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lateFailureRollsBackBothJpaAndJdbcBootstrapAndKeepsRecoveryCredential(boolean initialRoute) {
        doAnswer(invocation -> {
            entities.flush();
            assertThat(count("empresa")).isEqualTo(1);
            assertThat(count("tienda")).isEqualTo(1);
            assertThat(count("licencia")).isEqualTo(1);
            assertThat(count("terminal")).isEqualTo(1);
            assertThat(count("familia")).isEqualTo(1);
            assertThat(count("producto_identificador")).isEqualTo(1);
            assertThat(independentCompanyCount()).isZero();
            throw new IllegalStateException("test-only-late-provisioning-failure");
        }).when(audit).record(eq("LICENSE_SAAS_LINKED"), eq(AuditResult.EXITO), anyMap());

        assertThatThrownBy(() -> provision(initialRoute))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("test-only-late-provisioning-failure");

        assertBusinessDatabaseEmpty();
        verify(credentials).writeToken("test-only-installation-token");
        verify(credentials, never()).clearLinkRecoveryToken();
    }

    private LicenseSaasLinkResult provision(boolean initialRoute) {
        return initialRoute ? service.bootstrapInitialDatabase("LAB-PAIRING")
                : service.bootstrapEmptyDatabase("LAB-PAIRING");
    }

    private void assertProvisioned(LicenseSaasLinkResult result) {
        assertThat(count("empresa")).isEqualTo(1);
        assertThat(count("tienda")).isEqualTo(1);
        assertThat(count("licencia")).isEqualTo(1);
        assertThat(count("terminal")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select empresa_id from tienda where id = ?",
                UUID.class, result.localStoreId())).isEqualTo(result.localCompanyId());
        assertThat(jdbc.queryForObject("select codigo_tienda from tienda where id = ?",
                String.class, result.localStoreId())).isEqualTo("001");
        assertThat(jdbc.queryForObject("select count(*) from familia where tienda_id = ? "
                + "and family_code = '000' and predeterminada", Integer.class, result.localStoreId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from almacen where tienda_id = ? "
                + "and predeterminado", Integer.class, result.localStoreId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from impuesto_tienda where tienda_id = ? "
                + "and porcentaje = 7 and predeterminado", Integer.class, result.localStoreId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from producto_identificador where tienda_id = ? "
                + "and valor = '0'", Integer.class, result.localStoreId())).isEqualTo(1);
        assertThat(count("metodo_pago")).isEqualTo(8);
    }

    private void assertBusinessDatabaseEmpty() {
        for (String table : new String[] {"empresa", "tienda", "licencia", "terminal", "almacen",
                "familia", "familia_codigo_reservado", "impuesto_tienda", "metodo_pago",
                "producto", "producto_identificador", "producto_precio"}) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(installations.count()).isEqualTo(1);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private int independentCompanyCount() {
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
                var statement = connection.createStatement();
                var result = statement.executeQuery("select count(*) from " + SCHEMA + ".empresa")) {
            result.next();
            return result.getInt(1);
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @AfterAll
    static void cleanup() throws Exception {
        if (!SCHEMA.matches("license_initial_jpa_jdbc_[0-9a-f]{32}")) {
            throw new IllegalStateException("Unexpected test schema");
        }
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
                var statement = connection.createStatement()) {
            statement.execute("drop schema if exists " + SCHEMA + " cascade");
        }
    }

    private static LicenseSaasLinkResponse response() {
        Map<String, String> address = Map.of("linea1", "Test street", "ciudad", "Las Palmas",
                "codigoPostal", "35001", "provincia", "Las Palmas", "pais", "ES");
        return new LicenseSaasLinkResponse("LIC-LAB-ONLY", UUID.randomUUID(), UUID.randomUUID(),
                "B12345674", "SYNTHETIC LAB COMPANY", address, "001", "SYNTHETIC LAB STORE", address,
                "Atlantic/Canary", Instant.parse("2027-11-27T00:00:00Z"), LicenseSaasStatus.VALIDA,
                2, 1, 1, "B12345674", TaxpayerType.SOCIEDAD, TaxRegime.IGIC, CommercialProfile.MAYORISTA,
                LocalDate.of(2027, 1, 1), 3, NOW, "test-only-installation-token", "3500999");
    }

    @TestConfiguration
    static class Configuration {
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }
}
