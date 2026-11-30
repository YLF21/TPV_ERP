package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.tpverp.backend.catalog.ProductRepository;
import com.tpverp.backend.document.OpeningDebtRepository;
import com.tpverp.backend.document.VoucherRepository;
import com.tpverp.backend.document.VoucherStatus;
import com.tpverp.backend.inventory.StockLevelRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/** Invoked only by the packaged migrator test while its UUID/OID-owned database still exists.
 * No Spring application, web server, authentication, schedulers, SaaS client or payment service is started.
 */
public final class PackagedMigrationReadPathsMain {
    private PackagedMigrationReadPathsMain() {}

    public static void main(String[] args) throws Exception {
        assertThat(System.getenv("TPV_MIGRATION_PACKAGED_E2E")).isEqualTo("1");
        String url = System.getenv("TPV_DB_URL");
        assertThat(url).matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):[0-9]{1,5}/migrator_fresh_test_[a-f0-9]{32}_source");
        assertThat(args).hasSize(4);
        UUID company = UUID.fromString(args[0]), store = UUID.fromString(args[1]);
        try (var connection = DriverManager.getConnection(url, System.getenv("TPV_DB_USERNAME"), System.getenv("TPV_DB_PASSWORD"))) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            var dataSource = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(dataSource);
            assertThat(jdbc.queryForObject("select oid::text from pg_database where datname=current_database()", String.class)).isEqualTo(args[2]);
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            String before = jdbc.queryForObject("select migracion_datos::text from tienda where id=?", String.class, store);

            // These are the actual production JDBC read methods used by Gestión's historical screen/export.
            var history = new MigrationHistoryRepository(new NamedParameterJdbcTemplate(dataSource));
            var filter = new MigrationHistoryFilter(MigrationHistoryCategory.VENTA, null, null, null, null);
            var page = history.findDocuments(store, filter, 0, 20);
            assertThat(page.totalElements()).isEqualTo(1);
            assertThat(page.items()).hasSize(1);
            var document = history.findDocument(store, page.items().getFirst().id());
            assertThat(document.total()).isEqualByComparingTo("12.34");
            assertThat(document.cancelled()).isFalse();
            assertThat(history.findLines(store, document.id())).singleElement().satisfies(line -> {
                assertThat(line.quantity()).isEqualByComparingTo("1");
                assertThat(line.unitPrice()).isEqualByComparingTo("12.34");
                assertThat(line.total()).isEqualByComparingTo("12.34");
                assertThat(line.taxPercent()).isEqualByComparingTo("21");
                assertThat(line.base()).isEqualByComparingTo("10.20");
                assertThat(line.tax()).isEqualByComparingTo("2.14");
            });
            assertThat(history.sourceSnapshot(store, document.id()).path("fuente").path("Total").asText()).isEqualTo("12.3400");
            var totals = history.totals(store, filter);
            assertThat(totals.documents()).isEqualTo(1);
            assertThat(totals.countedDocuments()).isEqualTo(1);
            assertThat(totals.total()).isEqualByComparingTo("12.34");
            assertThat(history.findDocuments(UUID.randomUUID(), filter, 0, 20).items()).isEmpty();

            var debts = new OpeningDebtRepository(jdbc);
            assertThat(debts.list(store, company, false, 0, 20)).singleElement().satisfies(debt -> {
                assertThat(debt.outstanding()).isEqualByComparingTo("30");
                assertThat(debt.paid()).isZero();
                assertThat(debts.detail(debt.id(), store, company, false)).contains(debt);
            });
            assertThat(debts.list(store, company, true, 0, 20)).singleElement().satisfies(debt -> {
                assertThat(debt.outstanding()).isEqualByComparingTo("50");
                assertThat(debt.paid()).isZero();
            });
            assertThat(debts.list(store, UUID.randomUUID(), false, 0, 20)).isEmpty();

            // Minimal persistence factory only: maps the real entities and instantiates real Spring Data
            // repositories. DDL is forbidden and the shared PostgreSQL transaction is READ ONLY.
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("com.tpverp.backend");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.jdbc.time_zone", "UTC"));
            factory.afterPropertiesSet();
            try (var entityManager = factory.getObject().createEntityManager()) {
                entityManager.setFlushMode(jakarta.persistence.FlushModeType.COMMIT);
                var repositories = new JpaRepositoryFactory(entityManager);
                var products = repositories.getRepository(ProductRepository.class);
                assertThat(products.findByStoreIdOrderByNombre(store)).hasSize(10_001);
                // InventoryService.parseCursor(null) deliberately supplies this typed first-page sentinel.
                var selected = products.findPageByStoreId(store, "00999", null, null, null, false,
                        null, null, null, "", new UUID(0L, 0L), PageRequest.of(0, 20));
                assertThat(selected).singleElement().satisfies(product -> {
                    assertThat(product.getCode()).isEqualTo("00999");
                    assertThat(product.getBarcode()).isEqualTo("000001");
                    assertThat(product.getSalePrice()).isEqualByComparingTo("12.34");
                });
                var stock = repositories.getRepository(StockLevelRepository.class);
                assertThat(stock.findByProductId(selected.getFirst().getId())).singleElement()
                        .satisfies(level -> assertThat(level.getQuantity()).isEqualByComparingTo("-2.5"));
                assertThat(stock.sumQuantityByProductId(selected.getFirst().getId())).isEqualByComparingTo("-2.5");
                var vouchers = repositories.getRepository(VoucherRepository.class);
                var voucher = vouchers.findByCompanyIdAndCodeIgnoreCase(company, "1").orElseThrow();
                assertThat(voucher.balance()).isEqualByComparingTo("8.25");
                assertThat(voucher.status()).isEqualTo(VoucherStatus.ACTIVE);
                assertThat(voucher.expiresOn()).isNull();
                assertThat(vouchers.findByCompanyIdAndCodeIgnoreCase(company, "2").orElseThrow().status()).isEqualTo(VoucherStatus.CONSUMED);
                assertThat(vouchers.findByCompanyIdAndCodeIgnoreCase(company, "vale-a")).isEmpty();
                assertThat(vouchers.findByCompanyIdAndCodeIgnoreCase(company, "vale-b")).isEmpty();
                assertThat(vouchers.findByCompanyIdAndCodeIgnoreCase(UUID.randomUUID(), "1")).isEmpty();
            } finally { factory.destroy(); }
            assertThat(jdbc.queryForObject("show transaction_read_only", String.class)).isEqualTo("on");
            assertThat(jdbc.queryForObject("select migracion_datos::text from tienda where id=?", String.class, store)).isEqualTo(before);
            for (String table : java.util.List.of("documento_pago", "movimiento_caja", "registro_fiscal", "sync_outbox"))
                assertThat(jdbc.queryForObject("select count(*) from " + table, Long.class)).as(table).isZero();
            connection.rollback();
            Files.writeString(Path.of(args[3]), """
                    {"historicalListAndDetail":true,"historicalLineTax":true,"historicalTotalsExactlyOnce":true,
                    "catalogRepository":true,"stockRepository":true,"voucherLookupRepository":true,"openingDebtRepository":true,
                    "readOnlyTransaction":true,"bootApplicationStarted":false,"erpHttpOrUiVerified":false,"paymentsCreated":false}
                    """);
        }
    }
}
