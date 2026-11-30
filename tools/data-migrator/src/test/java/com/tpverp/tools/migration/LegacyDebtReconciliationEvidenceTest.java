package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class LegacyDebtReconciliationEvidenceTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HASH = "A".repeat(64);
    @TempDir Path temporary;

    @Test void matchingExplicitStatementReconcilesButNeverCreatesAnotherDebt() throws Exception {
        var debts = validate(rows("70.00"), statement());
        assertThat(debts).hasSize(1);
        assertThat(debts.getFirst().outstanding()).isEqualByComparingTo("70.00");
    }

    @Test void supplierStatementsUseOnlyTheSupplierCohortAndNeverCustomerDebtWithSameIdentity() throws Exception {
        var statement = statement();
        var entry = (ObjectNode) statement.at("/statements/0");
        entry.put("dailyTable", "proveedordiariototal"); entry.put("dailySourceRowId", "proveedordiariototal:1");
        ((ObjectNode) entry.path("documents").get(0)).put("table", "otrosinpagado");
        var supplierDebt = LegacyOpeningDebtPlanTest.source("otrosinpagado", "10", "100", "30");
        var customerDebt = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "10", "500", "10");
        var daily = new LegacyOpeningDebtPlan.Source("proveedordiariototal", Map.of("EmpresaID", "1", "Fecha", "2026-08-11", "Total", "70"), "proveedordiariototal:1");
        var debts = LegacyOpeningDebtPlan.validate(List.of(supplierDebt, customerDebt, daily), Set.of("1"), Set.of("1"),
                LegacyDebtReconciliationEvidence.read(plan(statement), HASH));
        assertThat(debts).hasSize(2);
        assertThat(debts.getFirst().outstanding()).isEqualByComparingTo("70.00");
    }

    @Test void sourceSessionUsesExactlyTheSameEvidenceValidationAsTheWriter() throws Exception {
        Path archive = temporary.resolve("debt-snapshot.BHB");
        var rows = rows("70.00");
        MasterDataTestFixtures.createArchive(archive, Map.of("cliente", List.of(MasterDataTestFixtures.customer("1")),
                "ticketsincobrado", List.of(rows.getFirst().values()), "clientediariototal", List.of(rows.get(1).values())));
        try (var session = new DesktopMigrationSession(JSON)) {
            session.open(archive);
            ObjectNode document = statement(); document.put("sourceSha256", session.sourceSha256());
            ObjectNode plan = plan(document); plan.put("version", 1); plan.put("sourceSha256", session.sourceSha256()); plan.putArray("rules");
            assertThat(LegacyOpeningDebtPlan.inspect(session, plan)).hasSize(1);
            JsonNode simulation = JSON.valueToTree(session.simulate(plan, null));
            assertThat(simulation.path("issues").toString()).doesNotContain("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION");
            ((ObjectNode) document.at("/statements/0/documents/0")).put("paidAtCutoff", "29.00");
            plan.set("debtReconciliationEvidence", plan(document).path("debtReconciliationEvidence"));
            assertThatThrownBy(() -> LegacyOpeningDebtPlan.inspect(session, plan)).hasMessage("DEBT_EVIDENCE_PAYMENT_STATE_MISMATCH");
        }
    }

    @Test void equalNumbersWithoutEvidenceStayUncomparableAndMismatchesCannotBeOverridden() throws Exception {
        assertThatThrownBy(() -> LegacyOpeningDebtPlan.validate(rows("70.00"), Set.of("1"), Set.of()))
                .hasMessage("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION");
        assertThatThrownBy(() -> validate(rows("69.99"), statement())).hasMessage("DEBT_DAILY_BALANCE_MISMATCH");
        var changed = statement(); ((ObjectNode) changed.at("/statements/0/documents/0")).put("paidAtCutoff", "20.00");
        assertThatThrownBy(() -> validate(rows("70.00"), changed)).hasMessage("DEBT_EVIDENCE_PAYMENT_STATE_MISMATCH");
    }

    @Test void rejectsIncompleteDuplicateAndOrphanDocuments() throws Exception {
        var incomplete = statement(); ((ObjectNode) incomplete.at("/statements/0")).putArray("documents");
        assertThatThrownBy(() -> validate(rows("70.00"), incomplete)).hasMessage("DEBT_EVIDENCE_DOCUMENT_SET_INCOMPLETE");
        var duplicate = statement(); ((tools.jackson.databind.node.ArrayNode) duplicate.at("/statements/0/documents")).add(duplicate.at("/statements/0/documents/0").deepCopy());
        assertThatThrownBy(() -> validate(rows("70.00"), duplicate)).hasMessage("DEBT_EVIDENCE_DUPLICATE_DOCUMENT");
        var orphan = statement(); ((ObjectNode) orphan.at("/statements/0/documents/0")).put("sourceId", "99");
        assertThatThrownBy(() -> validate(rows("70.00"), orphan)).hasMessage("DEBT_EVIDENCE_DOCUMENT_UNRESOLVED");
    }

    @Test void rejectsUnprovenSourceIdentityDateAndLaterSnapshotDocuments() throws Exception {
        var noDate = rows("70.00"); noDate.get(1).values().remove("Fecha");
        assertThatThrownBy(() -> validate(noDate, statement())).hasMessage("DEBT_DAILY_IDENTITY_DATE_UNPROVEN");
        var later = rows("70.00"); later.getFirst().values().put("Fecha", "2026-08-12");
        assertThatThrownBy(() -> validate(later, statement())).hasMessage("DEBT_EVIDENCE_CUTOFF_UNPROVEN");
        var wrongParty = statement(); ((ObjectNode) wrongParty.at("/statements/0")).put("partyId", "2");
        assertThatThrownBy(() -> validate(rows("70.00"), wrongParty)).hasMessage("DEBT_EVIDENCE_COHORT_MISMATCH");
        var wrongMeaning = statement(); ((ObjectNode) wrongMeaning.at("/statements/0")).put("meaning", "DAILY_SALES");
        assertThatThrownBy(() -> validate(rows("70.00"), wrongMeaning)).hasMessage("DEBT_EVIDENCE_MEANING_UNSUPPORTED");
    }

    @Test void rejectsWrongSourceHashTamperedBytesAndOversizedEvidence() throws Exception {
        ObjectNode differentSource = statement(); differentSource.put("sourceSha256", "B".repeat(64));
        assertThatThrownBy(() -> validate(rows("70.00"), differentSource)).hasMessage("DEBT_EVIDENCE_SOURCE_MISMATCH");
        var tampered = plan(statement()); ((ObjectNode) tampered.path("debtReconciliationEvidence")).put("sha256", "0".repeat(64));
        assertThatThrownBy(() -> LegacyDebtReconciliationEvidence.read(tampered, HASH)).hasMessage("DEBT_EVIDENCE_HASH_MISMATCH");
        var large = plan(statement()); ((ObjectNode) large.path("debtReconciliationEvidence")).put("json", "x".repeat(512 * 1024 + 1));
        assertThatThrownBy(() -> LegacyDebtReconciliationEvidence.read(large, HASH)).hasMessage("DEBT_EVIDENCE_SIZE_INVALID");
    }

    private static List<LegacyOpeningDebtPlan.Debt> validate(List<LegacyOpeningDebtPlan.Source> sources, ObjectNode statement) throws Exception {
        return LegacyOpeningDebtPlan.validate(sources, Set.of("1"), Set.of(), LegacyDebtReconciliationEvidence.read(plan(statement), HASH));
    }
    private static List<LegacyOpeningDebtPlan.Source> rows(String dailyTotal) {
        var source = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "10", "100.00", "30.00");
        return List.of(source, new LegacyOpeningDebtPlan.Source("clientediariototal", new LinkedHashMap<>(Map.of("EmpresaID", "1", "Fecha", "2026-08-11", "Total", dailyTotal)), "clientediariototal:1"));
    }
    private static ObjectNode statement() {
        return (ObjectNode) JSON.readTree("""
                {"format":"MIGRACION_DATOS_DEBT_STATEMENT_V1","sourceSha256":"%s","statements":[{
                 "dailyTable":"clientediariototal","dailySourceRowId":"clientediariototal:1","partyId":"1",
                 "cutoffDate":"2026-08-11","meaning":"CLOSING_OUTSTANDING","statementReference":"SIGNED-ACCOUNT-STATEMENT-2026-08-11",
                 "documents":[{"table":"ticketsincobrado","sourceId":"10","date":"2026-08-11","originalTotal":"100.00",
                 "paidAtCutoff":"30.00","outstandingAtCutoff":"70.00"}]}]}
                """.formatted(HASH));
    }
    private static ObjectNode plan(ObjectNode statement) throws Exception {
        String text = JSON.writeValueAsString(statement);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        return JSON.valueToTree(Map.of("debtReconciliationEvidence", Map.of("sha256", digest, "json", text)));
    }
}
