package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DesktopHistoryImportWriterTest {
    @Test void historicalIdentityContainsOnlyUnverifiedOriginalIdentificationAndAddress() {
        var source = new java.util.LinkedHashMap<>(MasterDataTestFixtures.customer("001"));
        source.put("CIF", "ERRATA original"); source.put("Domicilio", "Original street");
        source.put("BancoCuentaNo", "secret-account"); source.put("Email", "private@example.test");
        source.put("LoginPassword", "secret-login"); source.put("Observacion", "internal-note");
        var identity = DesktopHistoryImportWriter.historicalCustomerIdentity(source);
        assertThat(identity).containsEntry("EmpresaID", "001").containsEntry("CIF", "ERRATA original")
                .containsEntry("Domicilio", "Original street");
        assertThat(identity).doesNotContainKeys("BancoCuentaNo", "Email", "LoginPassword", "Observacion", "TarjetaSocioID", "PersonaContacto");
        assertThat(source).containsEntry("BancoCuentaNo", "secret-account");
    }

    @Test void importsOriginalTotalsAndLinksInErpBookWithoutFiscalOrCashEffects() throws Exception {
        Connection connection=mock(Connection.class);
        Map<String,PreparedStatement> statements=new HashMap<>();
        when(connection.prepareStatement(anyString())).thenAnswer(call->{
            String sql=call.getArgument(0);
            var statement=mock(PreparedStatement.class);
            when(statement.executeQuery()).thenReturn(mock(ResultSet.class));
            statements.put(sql,statement); return statement;
        });
        var session=mock(DesktopMigrationSession.class);
        var ticket=HistoricalDocumentTestFixtures.ticket("001","2026-08-20","0","12.3401","12.34","1","Factura","002");
        var invoice=HistoricalDocumentTestFixtures.document("002","2026-08-20","0","12.3401234567890123456","0");
        var tax=HistoricalDocumentTestFixtures.invoiceTaxTotal("002","2026-08-20","12.3401234567890123456");
        var ticketTax=HistoricalDocumentTestFixtures.invoiceTaxTotal("001","2026-08-20","12.340100000000001");
        var line=HistoricalDocumentTestFixtures.line("001","00003","Original product","2","9.1234");
        Map<String,List<Map<String,String>>> data=Map.of("ticket",List.of(ticket),"factura",List.of(invoice),"ticketarticulo",List.of(line),"facturaivatotal",List.of(tax),"ticketivatotal",List.of(ticketTax));
        doAnswer(call->{
            String table=call.getArgument(0); Consumer<DesktopMigrationTransform.Preview> consumer=call.getArgument(2);
            // Even a different derived preview cannot rewrite immutable historical source money.
            for(var values:data.getOrDefault(table,List.of())) consumer.accept(new DesktopMigrationTransform.Preview(table+":1",values,
                    Map.of("Total","999", "Precio","999", "BaseImponible","999"),List.of(),List.of()));
            return null;
        }).when(session).forEachTable(anyString(),any(JsonNode.class),any());
        new DesktopHistoryImportWriter(connection,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID())
                .write(session,JsonMapper.builder().build().createObjectNode());
        String documentSql=statements.keySet().stream().filter(sql->sql.startsWith("insert into documento(")).findFirst().orElseThrow();
        assertThat(documentSql).contains("'HISTORICO'");
        verify(statements.get(documentSql)).setObject(7,new BigDecimal("12.3401"));
        verify(statements.get(documentSql)).setObject(7,new BigDecimal("12.3401234567890123456"));
        verify(statements.get(documentSql)).setObject(eq(10),argThat(value -> value instanceof String s && s.contains("\"incluir_en_agregados\":true") && s.contains("\"tabla\":\"ticket\"")
                && s.contains("\"BaseImponible\":\"12.340100000000001\"")));
        verify(statements.get(documentSql)).setObject(eq(10),argThat(value -> value instanceof String s && s.contains("\"incluir_en_agregados\":false") && s.contains("\"tabla\":\"factura\"") && s.contains("\"BaseImponible\":\"12.3401234567890123456\"")));
        String lineSql=statements.keySet().stream().filter(sql->sql.startsWith("insert into documento_linea")).findFirst().orElseThrow();
        verify(statements.get(lineSql)).setObject(12,null);
        verify(statements.get(lineSql)).setObject(8,new BigDecimal("2"));
        verify(statements.get(lineSql)).setObject(9,new BigDecimal("9.1234"));
        verify(statements.get(lineSql)).setObject(eq(15),argThat(value -> value instanceof String s && s.contains("Original product") && s.contains("9.1234") && !s.contains("999")));
        assertThat(statements.keySet()).noneMatch(sql->sql.contains("historico_documento_migrado")||sql.contains("verifactu")||sql.contains("movimiento_caja")||sql.contains("movimiento_stock"));
        assertThat(statements.keySet()).anyMatch(sql->sql.contains("insert into documento_relacion")&&sql.contains("'FACTURA_DE'"));
        verify(connection,never()).commit();
    }

    @Test void originalTicketAndIndependentInvoiceCountButDerivedCancelledAndDeliveryNotesDoNot() {
        assertThat(DesktopHistoryImportWriter.countsInTotals("ticket",false,true)).isTrue();
        assertThat(DesktopHistoryImportWriter.countsInTotals("factura",false,true)).isTrue();
        assertThat(DesktopHistoryImportWriter.countsInTotals("factura",false,false)).isFalse();
        assertThat(DesktopHistoryImportWriter.countsInTotals("ticket",true,true)).isFalse();
        assertThat(DesktopHistoryImportWriter.countsInTotals("albaran",false,true)).isFalse();
        assertThat(DesktopHistoryImportWriter.countsInTotals("albaranproveedor",false,true)).isFalse();
    }

}
