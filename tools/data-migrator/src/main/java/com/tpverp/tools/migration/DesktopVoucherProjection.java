package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

/** Every voucher keeps its exact document number. Localizers are source metadata, never identities. */
final class DesktopVoucherProjection {
    private final Map<String, List<String>> documents = new HashMap<>();

    static DesktopVoucherProjection inspect(Consumer<Consumer<DesktopMigrationTransform.Preview>> scan) {
        var result = new DesktopVoucherProjection();
        scan.accept(row -> {
            result.documents.computeIfAbsent(key(row.source().get("DocumentoNo")), ignored -> new ArrayList<>()).add(row.sourceRowId());
        });
        return result;
    }

    DesktopMigrationTransform.Preview apply(DesktopMigrationTransform.Preview row) {
        var result = new LinkedHashMap<>(row.result());
        var findings = new ArrayList<>(row.issues());
        var changes = new ArrayList<>(row.changes());
        String document = row.source().get("DocumentoNo"), localizer = row.source().get("Localizador");
        String code = document;
        result.put("targetVoucherDocumentNumber", document);
        result.put("targetVoucherOriginalLocalizer", localizer);
        result.put("targetVoucherCode", code);
        result.put("targetVoucherCodeMode", "DOCUMENT_NUMBER");
        if (!validCode(document)) add(findings, "VOUCHER_DOCUMENT_NUMBER_INVALID", "DocumentoNo");
        if (documents.getOrDefault(key(document), List.of()).size() > 1)
            add(findings, "VOUCHER_DOCUMENT_NUMBER_DUPLICATE", "DocumentoNo");
        try {
            var state = state(row.source(), LocalDate.now(ZoneOffset.UTC));
            result.put("targetVoucherInitialAmount", state.amount().toPlainString());
            result.put("targetVoucherBalance", state.balance().toPlainString());
            result.put("targetVoucherStatus", state.status());
            result.put("targetVoucherCreatedOn", state.created().toString());
            result.put("targetVoucherExpiresOn", state.expiry() == null ? null : state.expiry().toString());
        } catch (IllegalArgumentException error) {
            add(findings, error.getMessage(), error.getMessage().contains("EXPIRED") ? "FechaCaducada"
                    : error.getMessage().contains("DATE") ? "Fecha" : error.getMessage().contains("STATE") ? "Usado" : "Importe");
        }
        return new DesktopMigrationTransform.Preview(row.sourceRowId(), row.source(), result, changes, findings);
    }

    static State state(Map<String, String> source, LocalDate today) {
        BigDecimal amount;
        try { amount = new BigDecimal(source.getOrDefault("Importe", "").strip()).setScale(2, RoundingMode.UNNECESSARY); }
        catch (RuntimeException error) { throw DesktopMigrationTransform.invalid("VOUCHER_AMOUNT_INVALID"); }
        DesktopMigrationTransform.require(amount.signum() > 0 && amount.precision() <= 19, "VOUCHER_AMOUNT_INVALID");
        boolean consumed = flag(source.get("Usado")), expired = flag(source.get("Caducado"));
        LocalDate created = date(source.get("Fecha"), "VOUCHER_DATE_INVALID");
        LocalDate expiry = date(source.get("FechaCaducada"), "VOUCHER_EXPIRED_DATE_INVALID");
        DesktopMigrationTransform.require(created != null, "VOUCHER_DATE_REQUIRED");
        DesktopMigrationTransform.require(!expired || (expiry != null && expiry.isBefore(today)), "VOUCHER_EXPIRED_DATE_REQUIRED");
        return new State(amount, consumed ? BigDecimal.ZERO.setScale(2) : amount, consumed ? "CONSUMED" : "ACTIVE", created, expiry);
    }

    static void rejectLegacyDecisions(JsonNode resolution) {
        if (resolution == null) return;
        JsonNode data = resolution.has("resolution") ? resolution.path("resolution") : resolution;
        for (var group : data.path("vouchers")) {
            DesktopMigrationTransform.require(group.path("retainedSourceId").asText("").isBlank(), "RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
            for (var candidate : group.path("candidates"))
                DesktopMigrationTransform.require(candidate.path("replacementLocalizer").asText("").isBlank(), "RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
        }
    }

    /** Read-only check used by CHECK/PREPARE and again by the writer before the first insert. */
    static boolean verifyTarget(Connection connection, UUID store, DesktopMigrationSession session, JsonNode plan) {
        var canonical = new java.util.HashSet<String>();
        session.forEachTable("vale", plan, row -> {
            DesktopMigrationTransform.require(row.issues().stream().noneMatch(issue -> "BLOCKING".equals(issue.severity())), "IMPORT_PREVIEW_HAS_ERRORS");
            canonical.add(row.result().get("targetVoucherCode"));
        });
        var codes = List.copyOf(canonical);
        try {
            // The native lower(codigo) unique index is global. Localizers are never identities.
            for (int offset = 0; offset < codes.size(); offset += 500) {
                var array = connection.createArrayOf("text", codes.subList(offset, Math.min(offset + 500, codes.size())).toArray());
                try (var query = connection.prepareStatement("select exists(select 1 from vale where lower(codigo) in (select lower(code) from unnest(?::text[]) code))")) {
                    query.setArray(1, array);
                    try (var found = query.executeQuery()) {
                        DesktopMigrationTransform.require(found.next() && !found.getBoolean(1), "VOUCHER_CODE_ALREADY_EXISTS_IN_TARGET");
                    }
                } finally { array.free(); }
            }
        } catch (SQLException error) { throw new IllegalStateException("TARGET_VOUCHER_CODES_UNREADABLE", error); }
        return !canonical.isEmpty();
    }

    static Map<String,Object> policy() {
        return Map.of("version", 2, "canonicalCode", "DocumentoNo");
    }

    static void verifyPolicy(JsonNode policy) {
        DesktopMigrationTransform.require(tools.jackson.databind.json.JsonMapper.builder().build().valueToTree(policy()).equals(policy), "TARGET_VOUCHER_POLICY_INVALID");
    }

    static boolean validCode(String value) {
        return value != null && !value.isBlank() && value.length() <= 32 && value.equals(value.strip())
                && value.codePoints().noneMatch(cp -> Character.isISOControl(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }
    private static String key(String value) { return value == null ? "" : value.strip().toUpperCase(Locale.ROOT); }
    private static boolean flag(String value) {
        String normalized = value == null ? "" : value.strip();
        DesktopMigrationTransform.require(Set.of("0", "1", "-1").contains(normalized), "VOUCHER_STATE_INVALID");
        return !"0".equals(normalized);
    }
    private static LocalDate date(String value, String issue) {
        if (value == null || value.isBlank() || "0000-00-00".equals(value.strip())) return null;
        try { return LocalDate.parse(value.strip()); }
        catch (RuntimeException error) { throw DesktopMigrationTransform.invalid(issue); }
    }
    private static void add(List<DesktopMigrationTransform.Issue> issues, String code, String field) {
        issues.add(new DesktopMigrationTransform.Issue(code, "BLOCKING", field));
    }
    record State(BigDecimal amount, BigDecimal balance, String status, LocalDate created, LocalDate expiry) {}
}
