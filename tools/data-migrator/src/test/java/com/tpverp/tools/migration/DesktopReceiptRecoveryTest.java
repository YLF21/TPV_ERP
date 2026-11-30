package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.tpverp.tools.migration.postgres.TargetConnectionFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopReceiptRecoveryTest {
    final JsonMapper mapper=JsonMapper.builder().build();
    final UUID company=UUID.randomUUID(), store=UUID.randomUUID();
    ObjectNode receipt() {
        var result=mapper.createObjectNode(); result.put("version",1); result.put("empresaId",company.toString());
        result.put("tiendaId",store.toString()); result.put("id",UUID.randomUUID().toString());
        result.put("sourceSha256","A".repeat(64)); result.put("planSha256","B".repeat(64));
        result.put("estado","COMPLETADA"); result.put("finalizadoEn","2026-11-25T12:00:00Z");
        var rows=result.putArray("reconciliaciones");
        for (String scope:MigrationRunLedger.SCOPES) {
            var row=rows.addObject(); row.put("ambito",scope); row.put("registrosOrigen",1);
            row.put("registrosImportados",1); row.put("registrosOmitidos",0);
            row.put("totalOrigen","9007199254740993.123456789"); row.put("totalImportado","9007199254740993.123456789");
            row.putNull("resultadoCodigo"); row.put("secret","never exported");
        }
        result.put("credentials","never exported"); return result;
    }
    @Test void recoversOnlyMatchingScopeAndHashWithAnAllowlistedAggregatePayload() {
        var result=DesktopReceiptRecovery.decode(receipt(),company,store,"a".repeat(64));
        assertThat(result).containsEntry("status","CONFIRMED").containsEntry("retryAllowed",false);
        String json=mapper.writeValueAsString(result);
        assertThat(json).contains("9007199254740993.123456789").doesNotContain("secret","credentials","empresaId","tiendaId");
        assertThat(DesktopReceiptRecovery.decode(receipt(),company,UUID.randomUUID(),"A".repeat(64)))
                .containsEntry("status","UNVERIFIABLE").containsEntry("retryAllowed",false);
        assertThat(DesktopReceiptRecovery.decode(receipt(),company,store,"C".repeat(64)))
                .containsEntry("status","NOT_FOUND").containsEntry("retryAllowed",false);
    }
    @Test void recoveredPartyOmissionsMustMatchStoredReconciliationAndCannotCarryIdentityData() {
        var data=receipt();
        var audit=data.putObject("sourceOnlyParties");
        audit.put("status","SOLO_ORIGEN"); audit.put("customers",1); audit.put("suppliers",0);
        audit.put("supplierContacts",0); audit.put("productSupplierLinks",0); audit.put("evidenceSha256","C".repeat(64));
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        for (var row:data.path("reconciliaciones")) if ("CLIENTES".equals(row.path("ambito").asText())) {
            var r=(ObjectNode)row; r.put("registrosImportados",0); r.put("registrosOmitidos",1);
            r.put("resultadoCodigo",MigrationSourceExpectations.PARTY_OMISSION_CODE);
        }
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","CONFIRMED");
        audit.put("rowName","private");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        data.remove("sourceOnlyParties");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
    }
    @Test void malformedOrIncompleteReceiptNeverClaimsCompletion() {
        var data=receipt(); data.withArray("reconciliaciones").remove(0);
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        data=receipt(); ((ObjectNode)data.path("reconciliaciones").get(0)).put("registrosImportados",2);
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
    }
    @Test void olderCloneReceiptWithSameCompanyStoreAndSourceCannotConfirmPendingAttempt() {
        var data=receipt(); String id=data.path("id").asText();
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64),"B".repeat(64),id))
                .containsEntry("status","CONFIRMED").containsEntry("retryAllowed",false);
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64),"C".repeat(64),id))
                .containsEntry("status","UNVERIFIABLE");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64),"B".repeat(64),UUID.randomUUID().toString()))
                .containsEntry("status","UNVERIFIABLE");
    }
    @Test void legitimateOmissionsKeepExactMatchingTotalsAndNullableCountOnlyTotals() {
        var data=receipt(); var rows=data.withArray("reconciliaciones");
        var omitted=(ObjectNode)java.util.stream.StreamSupport.stream(rows.spliterator(),false)
                .filter(row -> "ESTADO_EXISTENCIAS".equals(row.path("ambito").asText())).findFirst().orElseThrow();
        omitted.put("registrosOrigen",3); omitted.put("registrosImportados",2);
        omitted.put("registrosOmitidos",1); omitted.put("resultadoCodigo","OMISION_EXISTENCIA_SIN_PRODUCTO");
        var countOnly=(ObjectNode)java.util.stream.StreamSupport.stream(rows.spliterator(),false)
                .filter(row -> "PRODUCTOS".equals(row.path("ambito").asText())).findFirst().orElseThrow();
        countOnly.putNull("totalOrigen"); countOnly.putNull("totalImportado");
        var result=DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64));
        assertThat(result).containsEntry("status","CONFIRMED");
        assertThat(mapper.writeValueAsString(result)).contains("9007199254740993.123456789","OMISION_EXISTENCIA_SIN_PRODUCTO");
        omitted.put("totalImportado","9007199254740993.123456788");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
    }
    @Test void queriesOnlyTheScopedStoreUsingReadOnlyConnectionWithoutWritesOrEmptyTargetChecks() throws Exception {
        var factory=mock(TargetConnectionFactory.class); var connection=mock(Connection.class);
        var query=mock(PreparedStatement.class); var row=mock(ResultSet.class);
        when(factory.openReadOnly()).thenReturn(connection); when(connection.prepareStatement(anyString())).thenReturn(query);
        when(query.executeQuery()).thenReturn(row); when(row.next()).thenReturn(true);
        when(row.getString(1)).thenReturn(mapper.writeValueAsString(receipt()));
        assertThat(new DesktopReceiptRecovery(mapper,factory).read(company,store,"A".repeat(64))).containsEntry("status","CONFIRMED");
        verify(connection).prepareStatement("select migracion_datos::text from tienda where id=? and empresa_id=?");
        verify(query).setObject(1,store); verify(query).setObject(2,company);
        verify(connection,never()).commit(); verify(connection,never()).setReadOnly(false);
        verify(query,never()).executeUpdate(); verify(connection).close();
    }
    @Test void missingAndFailedReadsNeverPermitRetry() throws Exception {
        var factory=mock(TargetConnectionFactory.class);
        when(factory.openReadOnly()).thenThrow(new IllegalStateException("credentials must not leak"));
        assertThat(new DesktopReceiptRecovery(mapper,factory).read(company,store,"A".repeat(64)))
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.of("status","UNVERIFIABLE","retryAllowed",false));
    }

    @Test void sourceOnlyRecoveryProjectsOnlyValidatedCountsAndRetainsPlanBinding() {
        var data=receipt();
        var item=data.putArray("sourceOnlyTables").addObject();
        item.put("table","country"); item.put("rowCount",12); item.put("status","SOLO_ORIGEN"); item.put("secret","hidden source value");
        var recovered=mapper.valueToTree(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64),"B".repeat(64),data.path("id").asText()));
        assertThat(recovered.path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(recovered.at("/receipt/sourceOnlyTables/0/rowCount").asLong()).isEqualTo(12);
        assertThat(recovered.toString()).doesNotContain("hidden source value","secret");
        item.put("table","stock");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        item.put("table","country"); item.put("rowCount",-1);
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        item.put("rowCount",1); item.put("status","MIGRATED");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        item.put("status","SOLO_ORIGEN"); data.withArray("sourceOnlyTables").add(item.deepCopy());
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
        data.putNull("sourceOnlyTables");
        assertThat(DesktopReceiptRecovery.decode(data,company,store,"A".repeat(64))).containsEntry("status","UNVERIFIABLE");
    }
}
