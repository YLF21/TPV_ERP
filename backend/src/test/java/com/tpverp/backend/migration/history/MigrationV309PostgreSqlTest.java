package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Exercises the actual DDL against an isolated legacy fixture. All DDL and data are rolled back. */
class MigrationV309PostgreSqlTest {
    @Test void backfillsExistingSuppliersAndKeepsSecondaryAddressesWhenLegacyWritersEditThePrimary() throws Exception {
        var url = System.getenv("TPV_ERP_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "Requires an explicitly configured test database");
        var schema = "migration_v309_" + UUID.randomUUID().toString().replace("-", "");
        try (var db = DriverManager.getConnection(url, System.getenv("TPV_ERP_TEST_DB_USER"), System.getenv("TPV_ERP_TEST_DB_PASSWORD"));
             var statement = db.createStatement();
             var ddl = Objects.requireNonNull(getClass().getResourceAsStream("/db/migration/V309__supplier_address_book.sql"))) {
            db.setAutoCommit(false);
            try {
                statement.execute("create schema " + schema);
                statement.execute("set local search_path to " + schema);
                statement.execute("""
                    create table proveedor(id uuid primary key, direccion text, codigo_postal text,
                      poblacion text, provincia text, pais text, telefono text, email text, observaciones text);
                    insert into proveedor(id, direccion, telefono, pais)
                      values('10000000-0000-0000-0000-000000000001', 'Fiscal', '100', 'ES');
                    """);
                statement.execute(new String(ddl.readAllBytes(), StandardCharsets.UTF_8));
                try (var backfill = statement.executeQuery("select addresses_json->0->>'id' = id::text, addresses_json#>>'{0,address,address}', addresses_json->0->>'phone' from proveedor")) {
                    assertThat(backfill.next()).isTrue();
                    assertThat(backfill.getBoolean(1)).isTrue();
                    assertThat(backfill.getString(2)).isEqualTo("Fiscal");
                    assertThat(backfill.getString(3)).isEqualTo("100");
                }
                statement.execute("""
                    update proveedor set addresses_json = addresses_json ||
                        '[{"id":"20000000-0000-0000-0000-000000000002","address":{"address":"Almacén"}}]'::jsonb;
                    update proveedor set direccion = 'Fiscal nueva', telefono = '200';
                    """);
                try (var updated = statement.executeQuery("select jsonb_array_length(addresses_json), addresses_json#>>'{0,address,address}', addresses_json->0->>'phone', addresses_json#>>'{1,address,address}', addresses_json->1->>'id' from proveedor")) {
                    assertThat(updated.next()).isTrue();
                    assertThat(updated.getInt(1)).isEqualTo(2);
                    assertThat(updated.getString(2)).isEqualTo("Fiscal nueva");
                    assertThat(updated.getString(3)).isEqualTo("200");
                    assertThat(updated.getString(4)).isEqualTo("Almacén");
                    assertThat(updated.getString(5)).isEqualTo("20000000-0000-0000-0000-000000000002");
                }
                statement.execute("insert into proveedor(id, direccion) values('30000000-0000-0000-0000-000000000003','Nueva')");
                try (var inserted = statement.executeQuery("select addresses_json#>>'{0,address,address}' from proveedor where direccion='Nueva'")) {
                    assertThat(inserted.next()).isTrue();
                    assertThat(inserted.getString(1)).isEqualTo("Nueva");
                }
                assertThatThrownBy(() -> statement.execute("update proveedor set addresses_json = '[]'::jsonb"))
                    .isInstanceOf(SQLException.class).hasMessageContaining("ck_proveedor_address_book");
            } finally {
                db.rollback();
            }
        }
    }
}
