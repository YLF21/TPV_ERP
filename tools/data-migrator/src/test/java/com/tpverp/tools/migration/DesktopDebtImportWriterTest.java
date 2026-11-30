package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DesktopDebtImportWriterTest {
    @Test void opensDocumentsAndReconcilesWithoutImportingAnyPaymentCashOrLoyalty() throws Exception {
        Connection connection = mock(Connection.class);
        List<String> sql = new ArrayList<>();
        when(connection.prepareStatement(anyString())).thenAnswer(call -> {
            String query = call.getArgument(0); sql.add(query);
            PreparedStatement statement = mock(PreparedStatement.class);
            ResultSet rows = mock(ResultSet.class);
            when(statement.executeQuery()).thenReturn(rows);
            when(rows.next()).thenReturn(true, false);
            when(rows.getTimestamp(1)).thenReturn(Timestamp.from(Instant.parse("2026-09-26T10:00:00Z")));
            when(rows.getObject(1, UUID.class)).thenReturn(UUID.randomUUID());
            return statement;
        });
        DesktopMigrationSession session = mock(DesktopMigrationSession.class);
        var customer = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "10", "100", "30");
        var supplier = LegacyOpeningDebtPlanTest.source("otrosinpagado", "20", "50", "10");
        when(session.schemaColumns()).thenReturn(Map.of("cliente", List.of("EmpresaID"), "proveedor", List.of("EmpresaID"),
                "ticketsincobrado", List.of("DocumentoNo"), "otrosinpagado", List.of("DocumentoNo")));
        doAnswer(call -> {
            String table = call.getArgument(0);
            Consumer<DesktopMigrationTransform.Preview> consumer = call.getArgument(2);
            Map<String, String> values = switch (table) {
                // Source identity is numeric but a retained display/source code may carry zero padding.
                case "cliente", "proveedor" -> Map.of("EmpresaID", "0001");
                case "ticketsincobrado" -> customer.values();
                case "otrosinpagado" -> supplier.values();
                default -> throw new AssertionError(table);
            };
            consumer.accept(new DesktopMigrationTransform.Preview(table + ":1", values, values, List.of(), List.of()));
            return null;
        }).when(session).forEachTable(anyString(), any(), any());
        new DesktopDebtImportWriter(connection, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
                .write(session, JsonMapper.builder().build().createObjectNode());
        assertThat(sql.stream().filter(q -> q.contains("insert into documento("))).hasSize(2);
        assertThat(sql.stream().filter(q -> q.contains("insert into migracion_apertura_operativa"))).hasSize(2);
        assertThat(sql.stream().filter(q -> q.contains("insert into migracion_reconciliacion"))).hasSize(2);
        assertThat(sql.stream().filter(q -> q.contains("from migracion_correspondencia")))
                .allMatch(q -> q.contains("ltrim(identificador_origen,'0')"));
        assertThat(sql).noneMatch(q -> q.contains("insert into documento_pago") || q.contains("movimiento_caja")
                || q.contains("movimiento_saldo") || q.contains("documento_linea") || q.contains("verifactu"));
        verify(connection, never()).commit();
    }
}
