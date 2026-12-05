package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.tpverp.tools.migration.backup.*;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.postgres.TargetDatabaseInspector;
import com.tpverp.tools.migration.preflight.*;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import com.tpverp.tools.migration.safety.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DesktopMigrationGatewayTest {
    @TempDir Path directory;
    final JsonMapper mapper=JsonMapper.builder().build();
    final UUID company=UUID.randomUUID(), store=UUID.randomUUID();
    final DesktopMigrationSession source=mock(DesktopMigrationSession.class);
    final MigrationSafetySession safety=mock(MigrationSafetySession.class);
    final MigrationSafetySessionFactory sessions=mock(MigrationSafetySessionFactory.class);
    final TargetDatabaseInspector inspector=mock(TargetDatabaseInspector.class);
    final PostgreSqlBackupService backups=mock(PostgreSqlBackupService.class);
    final DesktopMigrationGateway.ImportAction importer=mock(DesktopMigrationGateway.ImportAction.class);
    final DesktopMigrationGateway.ImportLedger ledger=mock(DesktopMigrationGateway.ImportLedger.class);
    final Connection connection=mock(Connection.class);
    final MigrationProperties properties=new MigrationProperties();
    DesktopMigrationGateway gateway;
    String hash;
    Path backupFile;

    @BeforeEach void setup() throws Exception {
        Path archive=directory.resolve("source.7z"); Files.writeString(archive,"synthetic source");
        hash=MigrationImportSql.sha256(Files.readAllBytes(archive));
        when(source.sourcePath()).thenReturn(archive); when(source.sourceSha256()).thenReturn(hash);
        when(source.planSha256(any())).thenReturn("B".repeat(64));
        when(source.sourceAnalysis()).thenReturn(new MigrationAnalysisReport("Migración de datos",16,16,hash,
                Instant.now().toString(),Map.of(),1,1,0,0,0,0,List.of(),List.of()));
        when(source.resolutions()).thenReturn(new MigrationResolutionTemplate(MigrationResolutionTemplate.FORMAT,hash,
                Instant.now().toString(),true,List.of(),List.of(),List.of()));
        when(source.validatedResolution(any(),any())).thenAnswer(call -> source.resolutions());
        when(source.dispatch(eq("SIMULATE"),any())).thenReturn(Map.of("accepted",true,"simulationSha256","C".repeat(64)));
        when(sessions.open()).thenReturn(safety); when(safety.connection()).thenReturn(connection);
        when(safety.exportSnapshot()).thenReturn("snapshot");
        when(connection.prepareStatement(anyString())).thenReturn(mock(PreparedStatement.class));
        when(inspector.inspect(connection,company,store,310)).thenReturn(new TargetInspection(310,0,0,1,true,true,true,0,0,
                Map.of("MIGRACIONES",0L),16,180003));
        when(inspector.identity(connection,company,store)).thenReturn(Map.of("companyId",company.toString(),"storeId",store.toString(),
                "companyName","Synthetic company","storeName","Synthetic store","database","synthetic_db","schema","public"));
        properties.setResolutionSealKey(Base64.getEncoder().encodeToString(new byte[32]));
        backupFile=directory.resolve("migracion-datos-"+"a".repeat(32)+".dump"); Files.writeString(backupFile,"synthetic backup");
        var manifest=new BackupManifest(1,"Migración de datos","a".repeat(32),Instant.now().toString(),"PG_DUMP_CUSTOM",
                18,18,18,16,100,16,MigrationImportSql.sha256(Files.readAllBytes(backupFile)),"ARCHIVE_CATALOG_READABLE",false,null);
        when(backups.create(any(),any(),anyLong(),anyInt(),anyString(),any())).thenReturn(manifest);
        when(ledger.finish(any(),any(),any(),any())).thenReturn(Map.of("estado","COMPLETADA"));
        gateway=new DesktopMigrationGateway(mapper,properties,source,sessions,inspector,backups,importer,java.time.Duration.ofMinutes(15),ledger);
    }

    JsonNode request() { return mapper.valueToTree(Map.of("companyId",company.toString(),"storeId",store.toString(),
            "backupDirectory",directory.toString(),"plan",Map.of("version",1,"sourceSha256",hash,"rules",List.of()))); }
    JsonNode prepare() { return mapper.valueToTree(gateway.dispatch("PREPARE",request())); }
    JsonNode confirmed(JsonNode prepared) { return mapper.valueToTree(Map.of("preparedToken",prepared.path("preparedToken").asText(),"confirm",true)); }

    @Test void sourceFreezeFailureHasSafeStageCodeAndDoesNotAttemptBackup() {
        // Preserve preflight's valid first analysis; fail only the source freeze's second read.
        when(source.sourceAnalysis()).thenReturn(new MigrationAnalysisReport("Migración de datos",16,16,hash,
                Instant.now().toString(),Map.of(),1,1,0,0,0,0,List.of(),List.of()),null);
        assertThatThrownBy(this::prepare).hasMessage("PREPARE_SOURCE_EXPECTATIONS_FAILED");
        verify(backups,never()).create(any(),any(),anyLong(),anyInt(),anyString(),any());
        verify(safety).close();
    }

    @Test void candidateReviewAndUndoInvalidatePreparedPlanWithoutValidateMembers() throws Exception {
        JsonNode prepared = prepare();
        var changed = request().path("plan").deepCopy();
        ((tools.jackson.databind.node.ObjectNode) changed).putArray("sourceOnlyTypoCustomers").add(1);
        gateway.dispatch("PARTY_REVIEW", mapper.valueToTree(Map.of("plan", changed)));
        verify(safety).close();
        assertThatThrownBy(() -> gateway.dispatch("IMPORT", confirmed(prepared))).hasMessage("PREPARATION_REQUIRED");
        clearInvocations(safety);
        ((tools.jackson.databind.node.ObjectNode) changed).putArray("sourceOnlyTypoCustomers");
        var changedRequest = (tools.jackson.databind.node.ObjectNode) request().deepCopy(); changedRequest.set("plan", changed);
        JsonNode second = mapper.valueToTree(gateway.dispatch("PREPARE", changedRequest));
        gateway.dispatch("PARTY_REVIEW", mapper.valueToTree(Map.of("plan", request().path("plan"))));
        verify(safety).close();
        assertThatThrownBy(() -> gateway.dispatch("IMPORT", confirmed(second))).hasMessage("PREPARATION_REQUIRED");
    }

    @Test void pagingSameReviewPlanDoesNotInvalidatePreparation() throws Exception {
        prepare();
        gateway.dispatch("PARTY_REVIEW", mapper.valueToTree(Map.of("plan", request().path("plan"), "page", 1)));
        verify(safety, never()).close();
        gateway.close();
    }

    @Test void retainsLeaseAcrossBackupAndCommitsOnlyAfterExplicitConfirmation() throws Exception {
        JsonNode prepared=prepare();
        assertThat(prepared.path("target").path("companyName").asText()).isEqualTo("Synthetic company");
        assertThat(prepared.path("target").path("database").asText()).isEqualTo("synthetic_db");
        verify(safety,never()).close(); verify(connection,never()).commit();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",mapper.valueToTree(Map.of("preparedToken",prepared.path("preparedToken").asText()))))
                .hasMessage("IMPORT_CONFIRMATION_REQUIRED");
        JsonNode result=mapper.valueToTree(gateway.dispatch("IMPORT",confirmed(prepared)));
        assertThat(result.path("completed").asBoolean()).isTrue();
        assertThat(result.path("migrationId").asText()).isEqualTo(prepared.path("expectedReceipt").path("migrationId").asText());
        assertThat(result.path("planSha256").asText()).isEqualTo(prepared.path("expectedReceipt").path("planSha256").asText());
        var order=inOrder(connection,importer,ledger,safety);
        order.verify(connection).setReadOnly(false);
        order.verify(ledger).start(eq(connection),any(),eq(company),eq(store),any(),any(),any(),any());
        order.verify(importer).write(eq(connection),any(),eq(company),eq(store),eq(source),any(),any());
        order.verify(ledger).verifySource(eq(connection),any(),eq(company),eq(store),any());
        order.verify(ledger).finish(eq(connection),any(),eq(company),eq(store));
        order.verify(connection).commit(); order.verify(safety).close();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("PREPARATION_REQUIRED");
    }

    @Test void identityChangeAfterPreparationRejectsImport() throws Exception {
        JsonNode prepared=prepare();
        when(inspector.identity(connection,company,store)).thenReturn(Map.of());
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("TARGET_CHANGED_AFTER_PREPARATION");
        verifyNoInteractions(importer); verify(connection,never()).commit();
    }

    @Test void alteredBackupOrSourceCannotReachWriter() throws Exception {
        JsonNode prepared=prepare(); Files.writeString(backupFile,"changed");
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("SOURCE_OR_BACKUP_CHANGED");
        verifyNoInteractions(importer); verify(connection,never()).commit(); verify(safety).close();
    }

    @Test void writerFailureRollsBackAndDoesNotOfferFalseCompletion() throws Exception {
        doThrow(new SQLException("synthetic constraint")).when(importer).write(any(),any(),any(),any(),any(),any(),any());
        JsonNode prepared=prepare();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("IMPORT_ROLLED_BACK");
        verify(connection,never()).commit(); verify(connection,atLeastOnce()).rollback();
    }

    @Test void ambiguousCommitRequiresStatusCheckInsteadOfBlindRetry() throws Exception {
        doThrow(new SQLException("connection lost")).when(connection).commit();
        JsonNode prepared=prepare();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("IMPORT_OUTCOME_UNKNOWN");
        verify(safety).close();
    }

    @Test void sourceSimulationBlockPreventsBackupAndDestinationConnection() {
        when(source.dispatch(eq("SIMULATE"),any())).thenReturn(Map.of("accepted",false,"issues",List.of("REQUIRED")));
        assertThat(prepare().path("accepted").asBoolean()).isFalse();
        verifyNoInteractions(sessions,backups,importer);
    }

    @Test void newSimulationInvalidatesPreparationAndReleasesLease() throws Exception {
        JsonNode prepared=prepare(); gateway.dispatch("SIMULATE",request());
        verify(safety).close();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("PREPARATION_REQUIRED");
        verifyNoInteractions(importer);
    }

    @Test void expiryReleasesLeaseEvenIfTheWindowSendsNoFurtherRequest() {
        gateway.close(); clearInvocations(source,safety);
        gateway=new DesktopMigrationGateway(mapper,properties,source,sessions,inspector,backups,importer,java.time.Duration.ofMillis(30),ledger);
        JsonNode prepared=prepare();
        verify(safety,timeout(2000)).close();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("PREPARATION_REQUIRED");
        verifyNoInteractions(importer); gateway.close();
    }

    @Test void freezesCanonicalValidatedDecisionsInsteadOfRawRendererValues() throws Exception {
        var arguments=(tools.jackson.databind.node.ObjectNode) request();
        arguments.set("resolution",mapper.valueToTree(Map.of("untrusted","raw input")));
        JsonNode prepared=mapper.valueToTree(gateway.dispatch("PREPARE",arguments));
        gateway.dispatch("IMPORT",confirmed(prepared));
        var decisions=org.mockito.ArgumentCaptor.forClass(JsonNode.class);
        verify(importer).write(any(),any(),any(),any(),any(),any(),decisions.capture());
        assertThat(decisions.getValue()).isEqualTo(mapper.valueToTree(source.resolutions()));
        assertThat(decisions.getValue().has("untrusted")).isFalse();
    }

    @Test void preservesBootstrapIdentifierAndRejectsSourceCollisionBeforeBackup() {
        when(inspector.existingProductIdentifiers(connection,store)).thenReturn(java.util.Set.of("0"));
        doAnswer(call -> {
            java.util.function.Consumer<DesktopMigrationTransform.Preview> consumer = call.getArgument(2);
            consumer.accept(new DesktopMigrationTransform.Preview("articulo:1",Map.of(),
                    Map.of("ArticuloID","00001","targetCode","0"),List.of(),List.of()));
            return null;
        }).when(source).forEachTable(eq("articulo"),any(),any());
        assertThatThrownBy(this::prepare).hasMessage("PRODUCT_IDENTIFIER_ALREADY_EXISTS_IN_TARGET");
        verifyNoInteractions(backups,importer); verify(safety).close();
    }

    @Test void failedMaterializedReconciliationCannotCommit() throws Exception {
        doThrow(new IllegalStateException("IMPORT_TOTAL_MISMATCH")).when(ledger).finish(any(),any(),any(),any());
        JsonNode prepared=prepare();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("IMPORT_ROLLED_BACK");
        verify(connection,never()).commit(); verify(connection,atLeastOnce()).rollback(); verify(safety).close();
    }

    @Test void independentSourceMismatchCannotReachFinishOrCommit() throws Exception {
        doThrow(new IllegalStateException("IMPORT_SOURCE_COUNT_MISMATCH_PRODUCTOS"))
                .when(ledger).verifySource(any(),any(),any(),any(),any());
        JsonNode prepared=prepare();
        assertThatThrownBy(()->gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("IMPORT_ROLLED_BACK");
        verify(ledger,never()).finish(any(),any(),any(),any());
        verify(connection,never()).commit(); verify(connection,atLeastOnce()).rollback();
    }

    @Test void sourceExpectationsAreFrozenAtPrepareNotRecomputedFromMutableImportInputs() throws Exception {
        JsonNode prepared=prepare();
        when(source.sourceAnalysis()).thenThrow(new IllegalStateException("must not rescan inventory after prepare"));
        gateway.dispatch("IMPORT",confirmed(prepared));
        var expected=org.mockito.ArgumentCaptor.forClass(MigrationSourceExpectations.class);
        verify(ledger).verifySource(any(),any(),eq(company),eq(store),expected.capture());
        assertThat(expected.getValue().sourceSha256()).isEqualTo(hash);
        assertThat(expected.getValue().sourceCounts()).hasSize(20).allSatisfy((scope,count)->assertThat(count).isZero());
    }

    @Test void freezesSourceOnlyDecisionForWriterAndAtomicReceiptDespiteLaterRequestMutation() throws Exception {
        var arguments=(tools.jackson.databind.node.ObjectNode)request();
        ((tools.jackson.databind.node.ObjectNode)arguments.path("plan")).putArray("sourceOnlyTables").add("country");
        var audit=List.<Map<String,Object>>of(Map.of("table","country","rowCount",3L,"status","SOLO_ORIGEN"));
        when(source.dispatch(eq("SIMULATE"),any())).thenReturn(Map.of("accepted",true,"simulationSha256","C".repeat(64),"sourceOnlyTables",audit));
        when(ledger.finish(any(),any(),any(),any(),eq(audit))).thenReturn(Map.of("estado","COMPLETADA","sourceOnlyTables",audit));
        JsonNode prepared=mapper.valueToTree(gateway.dispatch("PREPARE",arguments));
        ((tools.jackson.databind.node.ObjectNode)arguments.path("plan")).putArray("sourceOnlyTables").add("documentono");
        var result=mapper.valueToTree(gateway.dispatch("IMPORT",confirmed(prepared)));
        var frozen=org.mockito.ArgumentCaptor.forClass(JsonNode.class);
        verify(importer).write(any(),any(),any(),any(),any(),frozen.capture(),any());
        assertThat(frozen.getValue().path("sourceOnlyTables")).isEqualTo(mapper.valueToTree(List.of("country")));
        var order=inOrder(ledger,connection);
        order.verify(ledger).finish(eq(connection),any(),eq(company),eq(store),eq(audit));
        order.verify(connection).commit();
        assertThat(result.path("sourceOnlyTables")).isEqualTo(mapper.valueToTree(audit));
    }

    @Test void failureToPersistSourceOnlyAuditMustRollbackBeforeCommit() throws Exception {
        var audit=List.<Map<String,Object>>of(Map.of("table","country","rowCount",3L,"status","SOLO_ORIGEN"));
        when(source.dispatch(eq("SIMULATE"),any())).thenReturn(Map.of("accepted",true,"simulationSha256","C".repeat(64),"sourceOnlyTables",audit));
        doThrow(new SQLException("audit write failed")).when(ledger).finish(any(),any(),any(),any(),anyList());
        JsonNode prepared=prepare();
        assertThatThrownBy(() -> gateway.dispatch("IMPORT",confirmed(prepared))).hasMessage("IMPORT_ROLLED_BACK");
        verify(connection,never()).commit();
    }
}
