package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Exercised on a dedicated test database. All fixtures are local to this connection. */
@EnabledIfEnvironmentVariable(named = "TPV_TEST_DB_URL", matches = ".*(?:test|fixture).*")
class WarehouseInputReportMixedPostgreSqlTest {
    @Test
    void interleavesOriginalAndNativeWithoutGapsAcrossPagesAndRejectsUnrelatedHistory() throws Exception {
        try (var conn = DriverManager.getConnection(System.getenv("TPV_TEST_DB_URL"),
                System.getenv("TPV_TEST_DB_USERNAME"), System.getenv("TPV_TEST_DB_PASSWORD"))) {
            conn.setAutoCommit(false);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
            jdbc.execute("set local search_path to pg_temp");
            jdbc.execute("create temp table tienda(id uuid, empresa_id uuid, migracion_datos jsonb)");
            jdbc.execute("create temp table entrada_almacen(id uuid, tienda_id uuid, tipo_documento text, fecha date)");
            jdbc.execute("create temp table documento(id uuid, tienda_id uuid, tipo text, estado text, fecha date, origen_externo jsonb)");
            var store = UUID.randomUUID(); var company = UUID.randomUUID(); var shared = UUID.randomUUID();
            jdbc.update("insert into tienda values(?,?,jsonb_build_object('id','m','estado','COMPLETADA'))", store, company);
            jdbc.update("insert into entrada_almacen values(?,?,'ALBARAN_ENTRADA',date '2026-07-31')", shared, store);
            jdbc.update("insert into entrada_almacen values(?,?,'ENTRADA_ALMACEN',date '2026-07-31')", UUID.randomUUID(), store);
            var sql = """
                    insert into documento values(?,?,'ALBARAN_COMPRA','HISTORICO',date '2026-07-31',
                    jsonb_build_object('tabla','albaranproveedor','categoria','COMPRA','empresa_id',?::text,'migracion_id',?::text))
                    """;
            jdbc.update(sql, shared, store, company.toString(), "m");
            jdbc.update(sql, UUID.randomUUID(), store, company.toString(), "antigua");
            jdbc.update(sql, UUID.randomUUID(), store, UUID.randomUUID().toString(), "m");
            jdbc.update(sql, UUID.randomUUID(), UUID.randomUUID(), company.toString(), "m");
            var query = new WarehouseInputReportQueryRepository(new NamedParameterJdbcTemplate(jdbc));
            var type = WarehouseInputDocumentType.ALBARAN_ENTRADA;
            var day = LocalDate.of(2026, 7, 31);
            var sources = new ArrayList<String>(); String cursor = null;
            do {
                var page = query.findPage(store, type, day, day, cursor, 1);
                assertThat(page.items()).singleElement().satisfies(item -> assertThat(item.id()).isEqualTo(shared));
                sources.add(page.items().getFirst().source());
                assertThat(sources.size()).isLessThanOrEqualTo(2);
                cursor = page.nextCursor();
            } while (cursor != null);
            assertThat(sources).containsExactlyInAnyOrderElementsOf(List.of("MIGRATED", "NATIVE"));
            assertThat(query.findPage(store, WarehouseInputDocumentType.FACTURA_ENTRADA, day, day, null, 10).items()).isEmpty();
            assertThat(query.firstMigratedDate(store, type)).isEqualTo(day);
            jdbc.update("update tienda set migracion_datos='{}'::jsonb where id=?", store);
            assertThat(query.findPage(store, type, day, day, null, 10).items()).singleElement()
                    .satisfies(row -> assertThat(row.source()).isEqualTo("NATIVE"));
            conn.rollback();
        }
    }
}
