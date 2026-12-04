package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Real Hibernate flush ordering against an isolated, disposable PostgreSQL schema. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(FlywayPostgreSqlConfiguration.class)
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_USER", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TPV_ERP_TEST_DB_PASSWORD", matches = ".+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PendingSaleDraftReplacementPostgreSqlTest {
    private static final String URL = System.getenv("TPV_ERP_TEST_DB_URL");
    private static final String USER = System.getenv("TPV_ERP_TEST_DB_USER");
    private static final String PASSWORD = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
    private static final String SCHEMA = "pending_draft_" + UUID.randomUUID().toString().replace("-", "");

    static { execute("create schema " + SCHEMA); }

    @Autowired private CommercialDocumentRepository documents;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> URL + (URL.contains("?") ? "&" : "?")
                + "currentSchema=" + SCHEMA + ",public");
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
    }

    @AfterAll static void cleanup() { execute("drop schema if exists " + SCHEMA + " cascade"); }

    @ParameterizedTest
    @EnumSource(value = CommercialDocumentType.class, names = {"FACTURA_VENTA", "ALBARAN_VENTA"})
    void changingQuantityReplacesOccupiedPositionAndAdvancesVersion(CommercialDocumentType type) {
        var fixture = seed(type, false);
        var previousVersion = version(fixture);
        var previousLineId = lineId(fixture);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var draft = documents.findLockedDocument(fixture.documentId(), fixture.storeId()).orElseThrow();
            assertThat(draft.getLineas().getFirst().getId()).isEqualTo(previousLineId);
            assertThat(draft.getVersion()).isEqualTo(previousVersion);
            documents.replacePendingSaleDraft(draft, candidate(fixture, type, 3, false));
            documents.saveAndFlush(draft);
        });

        assertThat(version(fixture)).isGreaterThan(previousVersion);
        assertThat(lineId(fixture)).isNotEqualTo(previousLineId);
        assertThat(jdbc.queryForObject("select cantidad from documento_linea where documento_id=?",
                BigDecimal.class, fixture.documentId())).isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("select total from documento where id=?",
                BigDecimal.class, fixture.documentId())).isEqualByComparingTo("30");
        assertUnconfirmedWithoutEffects(fixture);
    }

    @Test
    void documentDiscountDependenciesAndUniqueOrderCanBeReplacedAndThenRemoved() {
        var fixture = seed(CommercialDocumentType.FACTURA_VENTA, true);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var draft = documents.findLockedDocument(fixture.documentId(), fixture.storeId()).orElseThrow();
            documents.replacePendingSaleDraft(draft,
                    candidate(fixture, CommercialDocumentType.FACTURA_VENTA, 3, true));
            documents.saveAndFlush(draft);
            assertThat(draft.getTotal()).isEqualByComparingTo("27");
        });
        assertThat(jdbc.queryForObject("""
                select count(*) from documento_linea discount
                join documento_linea source on source.id=discount.linea_origen_id
                join documento_ajuste adjustment on adjustment.id=discount.documento_ajuste_id
                where discount.documento_id=? and source.documento_id=discount.documento_id
                  and adjustment.documento_id=discount.documento_id
                """, Integer.class, fixture.documentId())).isOne();

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var draft = documents.findLockedDocument(fixture.documentId(), fixture.storeId()).orElseThrow();
            documents.replacePendingSaleDraft(draft,
                    candidate(fixture, CommercialDocumentType.FACTURA_VENTA, 4, false));
            documents.saveAndFlush(draft);
        });
        assertThat(jdbc.queryForObject("select count(*) from documento_ajuste where documento_id=?",
                Integer.class, fixture.documentId())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from documento_linea where documento_id=?",
                Integer.class, fixture.documentId())).isOne();
        assertThat(jdbc.queryForObject("select total from documento where id=?",
                BigDecimal.class, fixture.documentId())).isEqualByComparingTo("40");
        assertUnconfirmedWithoutEffects(fixture);
    }

    @Test
    void failureAfterReplacementFlushRestoresOriginalLinesAdjustmentsAmountsAndVersion() {
        var fixture = seed(CommercialDocumentType.FACTURA_VENTA, true);
        var previousVersion = version(fixture);
        var originalLines = jdbc.queryForList("select id from documento_linea where documento_id=? order by posicion",
                UUID.class, fixture.documentId());
        var originalAdjustments = jdbc.queryForList("select id from documento_ajuste where documento_id=?",
                UUID.class, fixture.documentId());

        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var draft = documents.findLockedDocument(fixture.documentId(), fixture.storeId()).orElseThrow();
            documents.replacePendingSaleDraft(draft,
                    candidate(fixture, CommercialDocumentType.FACTURA_VENTA, 3, true));
            documents.saveAndFlush(draft);
            throw new IllegalStateException("simulated_checkout_failure");
        })).hasMessage("simulated_checkout_failure");

        assertThat(version(fixture)).isEqualTo(previousVersion);
        assertThat(jdbc.queryForList("select id from documento_linea where documento_id=? order by posicion",
                UUID.class, fixture.documentId())).containsExactlyElementsOf(originalLines);
        assertThat(jdbc.queryForList("select id from documento_ajuste where documento_id=?",
                UUID.class, fixture.documentId())).containsExactlyElementsOf(originalAdjustments);
        assertThat(jdbc.queryForObject("select total from documento where id=?",
                BigDecimal.class, fixture.documentId())).isEqualByComparingTo("18");
        assertUnconfirmedWithoutEffects(fixture);
    }

    private void assertUnconfirmedWithoutEffects(Fixture fixture) {
        assertThat(jdbc.queryForObject("select estado from documento where id=?", String.class,
                fixture.documentId())).isEqualTo("BORRADOR");
        assertThat(jdbc.queryForObject("select origen_stock from documento where id=?", Boolean.class,
                fixture.documentId())).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from documento_pago where documento_id=?",
                Integer.class, fixture.documentId())).isZero();
    }

    private long version(Fixture fixture) {
        return jdbc.queryForObject("select version from documento where id=?", Long.class, fixture.documentId());
    }

    private UUID lineId(Fixture fixture) {
        return jdbc.queryForObject("select id from documento_linea where documento_id=? and posicion=1",
                UUID.class, fixture.documentId());
    }

    private Fixture seed(CommercialDocumentType type, boolean discounted) {
        return new TransactionTemplate(transactions).execute(status -> {
            var company = UUID.randomUUID();
            var store = UUID.randomUUID();
            var role = UUID.randomUUID();
            var operator = UUID.randomUUID();
            var warehouse = UUID.randomUUID();
            var tax = UUID.randomUUID();
            var family = UUID.randomUUID();
            var product = UUID.randomUUID();
            var address = "{\"linea1\":\"Test\",\"ciudad\":\"Test\",\"codigoPostal\":\"35001\",\"provincia\":\"Test\",\"pais\":\"ES\"}";
            jdbc.update("insert into empresa(id,tax_id,razon_social,domicilio_fiscal) values (?,?,'Test',cast(? as jsonb))",
                    company, "B" + company.toString().substring(0, 8), address);
            jdbc.update("""
                    insert into tienda(id,empresa_id,codigo_tienda,nombre,direccion,address_normalized_hash,timezone,moneda,locale)
                    values (?,?,'001','Test',cast(? as jsonb),?,'Atlantic/Canary','EUR','es-ES')
                    """, store, company, address, store.toString());
            jdbc.update("insert into rol(id,tienda_id,nombre,protegido) values (?,?,'ADMIN',true)", role, store);
            jdbc.update("insert into usuario(id,tienda_id,nombre,user_name,password_hash,rol_id,protegido) values (?,?,'ADMIN',?,'test',?,true)",
                    operator, store, operator.toString(), role);
            jdbc.update("insert into almacen(id,tienda_id,nombre,predeterminado) values (?,?,'GENERAL',true)", warehouse, store);
            jdbc.update("insert into impuesto_tienda(id,tienda_id,porcentaje) values (?,?,21)", tax, store);
            jdbc.update("insert into familia(id,tienda_id,nombre) values (?,?,'GENERAL')", family, store);
            jdbc.update("insert into producto(id,tienda_id,familia_id,impuesto_id,nombre) values (?,?,?,?,'Test')",
                    product, store, family, tax);
            var fixture = new Fixture(store, operator, warehouse, product, null);
            var draft = documents.saveAndFlush(candidate(fixture, type, 2, discounted));
            return new Fixture(store, operator, warehouse, product, draft.getId());
        });
    }

    private static CommercialDocument candidate(Fixture fixture, CommercialDocumentType type, int quantity,
            boolean discounted) {
        var draft = new CommercialDocument(fixture.storeId(), fixture.warehouseId(), type,
                LocalDate.of(2026, 12, 3), fixture.userId(), BigDecimal.ZERO);
        var product = new DocumentLine(draft, fixture.productId(), 1, quantity, "P-1", "Producto", "VENTA",
                new BigDecimal("10.00"), BigDecimal.ZERO, true, "IVA", new BigDecimal("21"));
        draft.addLine(product);
        if (discounted) {
            DocumentPercentDiscountAllocator.apply(draft, new BigDecimal("10"), Set.of(fixture.productId()));
            var discount = draft.getLineas().getLast();
            var adjustment = new DocumentAdjustment(draft, "MANUAL_PERCENT", 1, new BigDecimal("10"),
                    product.getTotal(), discount.getTotal().abs(), fixture.userId(), Instant.now(), null, null, null);
            draft.addAdjustment(adjustment);
            discount.linkDocumentAdjustment(adjustment.getId(), product.getId());
        }
        return draft;
    }

    private static void execute(String sql) {
        try (var connection = DriverManager.getConnection(URL, USER, PASSWORD);
                var statement = connection.createStatement()) {
            PendingSalePostgreSqlFixtureGuard.requireTestDatabase(connection);
            statement.execute(sql);
        } catch (Exception error) { throw new IllegalStateException("PostgreSQL test schema setup failed", error); }
    }

    private record Fixture(UUID storeId, UUID userId, UUID warehouseId, UUID productId, UUID documentId) { }
}
