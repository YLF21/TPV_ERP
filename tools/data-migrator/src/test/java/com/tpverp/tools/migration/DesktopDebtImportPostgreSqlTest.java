package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DesktopDebtImportPostgreSqlTest {
    @Test void writerResolvesZeroPaddedPartyIdentityWithoutLosingSourceCodeOrOpeningCash() throws Exception {
        String url = System.getenv("TPV_ERP_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "Requires an explicitly configured test database");
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID(), customer = UUID.randomUUID();
            initializeStore(connection, company, store);
            connection.setAutoCommit(false);
            start(connection, migration, company, store, "A".repeat(64), "B".repeat(64));
            update(connection, """
                    insert into cliente(id,empresa_id,client_id,client_code_store_id,nombre_fiscal,tipo_documento,numero_documento)
                    values (?,?,'C-001-000001',?,'Test customer','OTRO','TEST-0001')
                    """, customer, company, store);
            update(connection, """
                    insert into migracion_correspondencia(id,migracion_id,empresa_id,tienda_id,entidad_destino,
                        tabla_origen,identificador_origen,identificador_destino,contenido_origen_sha256)
                    values (?,?,?,?,'CLIENTE','cliente','0001',?,?)
                    """, UUID.randomUUID(), migration, company, store, customer, "A".repeat(64));
            var source = mock(DesktopMigrationSession.class);
            when(source.schemaColumns()).thenReturn(Map.of("cliente", List.of("EmpresaID"), "ticketsincobrado", List.of("DocumentoNo")));
            var debt = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "10", "50", "20");
            doAnswer(call -> {
                String table = call.getArgument(0);
                Consumer<DesktopMigrationTransform.Preview> consumer = call.getArgument(2);
                Map<String, String> values = table.equals("cliente") ? Map.of("EmpresaID", "0001") : debt.values();
                consumer.accept(new DesktopMigrationTransform.Preview(table + ":1", values, values, List.of(), List.of()));
                return null;
            }).when(source).forEachTable(anyString(), any(), any());
            new DesktopDebtImportWriter(connection, migration, company, store).write(source, JsonMapper.builder().build().createObjectNode());
            assertThat(scalar(connection, "select count(*) from documento where tipo='APERTURA_DEUDA_CLIENTE' and total=30 and creado_por is null and almacen_id is null")).isOne();
            assertThat(scalar(connection, "select count(*) from migracion_correspondencia where identificador_origen='0001'")).isOne();
            assertThat(scalar(connection, "select count(*) from migracion_apertura_operativa where entidad_destino='DOCUMENTO_DEUDA_CLIENTE' and valor_destino=30")).isOne();
            assertThat(scalar(connection, "select count(*) from documento_pago")).isZero();
            assertThat(scalar(connection, "select count(*) from movimiento_caja")).isZero();
            assertThat(scalar(connection, "select count(*) from member_balance_movement")).isZero();
            assertThat(scalar(connection, "select count(*) from registro_fiscal")).isZero();
            connection.rollback();
        }
    }
}
