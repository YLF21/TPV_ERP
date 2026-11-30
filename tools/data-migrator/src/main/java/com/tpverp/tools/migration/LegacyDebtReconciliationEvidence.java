package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Explicit analyst-supplied statement bound to the source snapshot, never an override of its amounts. */
final class LegacyDebtReconciliationEvidence {
    private final Map<String, JsonNode> statements = new HashMap<>();
    private final Set<String> used = new HashSet<>();

    static LegacyDebtReconciliationEvidence read(JsonNode plan, String sourceHash) {
        var evidence = new LegacyDebtReconciliationEvidence();
        JsonNode envelope = plan == null ? null : plan.get("debtReconciliationEvidence");
        if (envelope == null || envelope.isNull()) return evidence;
        require(envelope.isObject() && envelope.path("json").isTextual() && envelope.path("sha256").isTextual(), "DEBT_EVIDENCE_FORMAT_INVALID");
        byte[] bytes = envelope.path("json").asText().getBytes(StandardCharsets.UTF_8);
        require(bytes.length > 0 && bytes.length <= 512 * 1024, "DEBT_EVIDENCE_SIZE_INVALID");
        try {
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            require(actual.equalsIgnoreCase(envelope.path("sha256").asText()), "DEBT_EVIDENCE_HASH_MISMATCH");
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
        JsonNode document;
        try { document = JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build().readTree(bytes); }
        catch (RuntimeException exception) { throw new IllegalArgumentException("DEBT_EVIDENCE_FORMAT_INVALID"); }
        require(document != null && document.isObject()
                && "MIGRACION_DATOS_DEBT_STATEMENT_V1".equals(document.path("format").asText()), "DEBT_EVIDENCE_FORMAT_INVALID");
        require(sourceHash.equalsIgnoreCase(document.path("sourceSha256").asText()), "DEBT_EVIDENCE_SOURCE_MISMATCH");
        require(document.path("statements").isArray() && !document.path("statements").isEmpty(), "DEBT_EVIDENCE_STATEMENTS_REQUIRED");
        Set<String> cohorts = new HashSet<>();
        for (JsonNode statement : document.path("statements")) {
            String table = text(statement, "dailyTable"), rowId = text(statement, "dailySourceRowId");
            require(Set.of("clientediariototal", "proveedordiariototal").contains(table)
                    && rowId.matches(java.util.regex.Pattern.quote(table) + ":[1-9][0-9]{0,17}"), "DEBT_EVIDENCE_ROW_INVALID");
            require(evidence.statements.putIfAbsent(rowId, statement) == null, "DEBT_EVIDENCE_DUPLICATE_STATEMENT");
            require("CLOSING_OUTSTANDING".equals(text(statement, "meaning")), "DEBT_EVIDENCE_MEANING_UNSUPPORTED");
            require(!text(statement, "statementReference").isBlank() && text(statement, "statementReference").length() <= 255, "DEBT_EVIDENCE_REFERENCE_REQUIRED");
            String party = identity(text(statement, "partyId"));
            LocalDate cutoff = date(text(statement, "cutoffDate"));
            require(cohorts.add(table + ":" + party + ":" + cutoff), "DEBT_EVIDENCE_DUPLICATE_STATEMENT");
        }
        return evidence;
    }

    void reconcile(LegacyOpeningDebtPlan.Source daily, List<LegacyOpeningDebtPlan.Debt> debts) {
        JsonNode statement = statements.get(daily.sourceRowId());
        if (statement == null) throw new LegacyOpeningDebtPlan.DailyBalanceNotComparable(daily.sourceRowId());
        used.add(daily.sourceRowId());
        // Identity and date must exist in the actual source; the annex cannot fabricate them.
        require(daily.values().containsKey("EmpresaID") && daily.values().containsKey("Fecha"), "DEBT_DAILY_IDENTITY_DATE_UNPROVEN");
        String party = identity(daily.values().get("EmpresaID"));
        LocalDate cutoff = date(daily.values().get("Fecha"));
        require(party.equals(identity(text(statement, "partyId"))) && cutoff.equals(date(text(statement, "cutoffDate")))
                && daily.table().equals(text(statement, "dailyTable")), "DEBT_EVIDENCE_COHORT_MISMATCH");
        boolean supplier = daily.table().equals("proveedordiariototal");
        var cohort = debts.stream().filter(debt -> debt.supplier() == supplier && debt.partyId().equals(party)).toList();
        // Future documents show that the current debt/payment snapshot is not this closing date.
        require(cohort.stream().noneMatch(debt -> debt.date().isAfter(cutoff)), "DEBT_EVIDENCE_CUTOFF_UNPROVEN");
        Map<String, LegacyOpeningDebtPlan.Debt> outstanding = new HashMap<>();
        for (var debt : cohort) if (debt.outstanding().signum() > 0) outstanding.put(debt.table() + ":" + debt.sourceId(), debt);
        require(statement.path("documents").isArray(), "DEBT_EVIDENCE_DOCUMENTS_REQUIRED");
        Set<String> seen = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode document : statement.path("documents")) {
            String key = text(document, "table") + ":" + identity(text(document, "sourceId"));
            require(seen.add(key), "DEBT_EVIDENCE_DUPLICATE_DOCUMENT");
            var debt = outstanding.get(key);
            require(debt != null, "DEBT_EVIDENCE_DOCUMENT_UNRESOLVED");
            require(debt.date().equals(date(text(document, "date"))), "DEBT_EVIDENCE_DOCUMENT_DATE_MISMATCH");
            BigDecimal original = money(document, "originalTotal"), paid = money(document, "paidAtCutoff"), remaining = money(document, "outstandingAtCutoff");
            require(original.compareTo(debt.originalTotal()) == 0 && paid.compareTo(debt.originallyPaid()) == 0
                    && remaining.compareTo(debt.outstanding()) == 0 && original.subtract(paid).compareTo(remaining) == 0,
                    "DEBT_EVIDENCE_PAYMENT_STATE_MISMATCH");
            total = total.add(remaining);
        }
        require(seen.equals(outstanding.keySet()), "DEBT_EVIDENCE_DOCUMENT_SET_INCOMPLETE");
        BigDecimal dailyTotal;
        try { dailyTotal = LegacyOpeningDebtPlan.exactMoney(new BigDecimal(daily.values().get("Total"))); }
        catch (RuntimeException exception) { throw new IllegalArgumentException("DEBT_AMOUNT_REQUIRED"); }
        require(total.compareTo(dailyTotal) == 0, "DEBT_DAILY_BALANCE_MISMATCH");
    }

    void finish() { require(used.equals(statements.keySet()), "DEBT_EVIDENCE_STATEMENT_UNRESOLVED"); }
    private static String text(JsonNode object, String field) {
        require(object.path(field).isTextual(), "DEBT_EVIDENCE_FIELD_REQUIRED"); return object.path(field).asText();
    }
    private static String identity(String value) {
        String id = LegacyOpeningDebtPlan.normalize(value);
        require(id.matches("[1-9][0-9]*"), "DEBT_EVIDENCE_IDENTITY_INVALID"); return id;
    }
    private static LocalDate date(String value) {
        try { LocalDate date = LocalDate.parse(value); require(date.getYear() > 0, "DEBT_EVIDENCE_DATE_INVALID"); return date; }
        catch (RuntimeException exception) { throw new IllegalArgumentException("DEBT_EVIDENCE_DATE_INVALID"); }
    }
    private static BigDecimal money(JsonNode document, String field) {
        try { return LegacyOpeningDebtPlan.exactMoney(new BigDecimal(text(document, field))); }
        catch (RuntimeException exception) { throw new IllegalArgumentException("DEBT_EVIDENCE_AMOUNT_INVALID"); }
    }
    private static void require(boolean condition, String code) { if (!condition) throw new IllegalArgumentException(code); }
}
