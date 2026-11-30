package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Conservative interpretation of the three explicit outstanding-document tables, never daily summaries. */
public final class LegacyOpeningDebtPlan {
    public static final List<String> TABLES = List.of("ticketsincobrado", "otrosincobrado", "otrosinpagado");

    public record Source(String table, Map<String, String> values, String sourceRowId) {
        public Source(String table, Map<String, String> values) { this(table, values, ""); }
    }
    /** Navigation metadata only; never places a party identity, amount or raw row in the exception. */
    public static final class DailyBalanceNotComparable extends IllegalArgumentException {
        private final String sourceRowId;
        DailyBalanceNotComparable(String sourceRowId) {
            super("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION"); this.sourceRowId = sourceRowId;
        }
        public String sourceRowId() { return sourceRowId; }
    }
    public record Debt(String table, String sourceId, String partyId, boolean supplier,
            LocalDate date, BigDecimal originalTotal, BigDecimal originallyPaid,
            BigDecimal outstanding, Map<String, String> source) {}

    private LegacyOpeningDebtPlan() {}

    public static List<Debt> inspect(DesktopMigrationSession session, JsonNode plan) {
        List<Source> rows = new ArrayList<>();
        for (String table : List.of("clientediariototal", "proveedordiariototal",
                "ticketsincobrado", "otrosincobrado", "otrosinpagado")) {
            if (session.schemaColumns().containsKey(table))
                session.forEachTable(table, plan, row -> rows.add(new Source(table, row.source(), row.sourceRowId())));
        }
        Set<String> customers = new HashSet<>(), suppliers = new HashSet<>();
        Set<String> ambiguousCustomers = new HashSet<>(), ambiguousSuppliers = new HashSet<>();
        for (String table : List.of("cliente", "proveedor")) {
            if (session.schemaColumns().containsKey(table))
                session.forEachTable(table, plan, row -> {
                    String id = normalize(row.source().get("EmpresaID"));
                    if (!(table.equals("cliente") ? customers : suppliers).add(id))
                        (table.equals("cliente") ? ambiguousCustomers : ambiguousSuppliers).add(id);
                });
        }
        var debts = validate(rows, customers, suppliers, LegacyDebtReconciliationEvidence.read(plan, session.sourceSha256()));
        for (var debt : debts)
            require(!(debt.supplier() ? ambiguousSuppliers : ambiguousCustomers).contains(debt.partyId()),
                    "DEBT_PARTY_IDENTITY_COLLISION");
        return debts;
    }

    static List<Debt> validate(List<Source> sources, Set<String> customers, Set<String> suppliers) {
        return validate(sources, customers, suppliers, LegacyDebtReconciliationEvidence.read(null, ""));
    }

    static List<Debt> validate(List<Source> sources, Set<String> customers, Set<String> suppliers, LegacyDebtReconciliationEvidence evidence) {
        List<Debt> debts = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (Source source : sources) {
            Map<String, String> row = source.values();
            if (source.table().equals("clientediariototal") || source.table().equals("proveedordiariototal")) {
                continue;
            }
            require(TABLES.contains(source.table()), "DEBT_SOURCE_UNSUPPORTED");
            boolean supplier = source.table().equals("otrosinpagado");
            String sourceId = identity(row, "DocumentoNo"), partyId = identity(row, "EmpresaID");
            require((supplier ? suppliers : customers).contains(partyId), "DEBT_PARTY_UNRESOLVED");
            require(decimal(row, "DescuentoExtra").signum() == 0
                    && decimal(row, "EnvioGasto").signum() == 0, "DEBT_ADJUSTMENT_REQUIRES_DECISION");
            BigDecimal total = exactMoney(decimal(row, "Total"));
            BigDecimal paid = exactMoney(decimal(row, supplier ? "PagoTotal" : "CobroTotal"));
            require(total.signum() >= 0 && paid.signum() >= 0 && paid.compareTo(total) <= 0,
                    "DEBT_AMOUNT_REQUIRES_DECISION");
            String key = (supplier ? "S:" : "C:") + partyId + ":";
            require(identities.add(key + sourceId), "DEBT_DUPLICATE_REFERENCE");
            String original = normalize(row.get("DocumentoNoOriginal"));
            if (!original.isEmpty() && !original.equals("0") && !original.equals(sourceId))
                require(identities.add(key + original), "DEBT_DUPLICATE_REFERENCE");
            LocalDate date;
            try { date = LocalDate.parse(row.getOrDefault("Fecha", "")); }
            catch (RuntimeException e) { throw new IllegalArgumentException("DEBT_DATE_REQUIRED"); }
            require(date.getYear() > 0, "DEBT_DATE_REQUIRED");
            BigDecimal outstanding = exactMoney(total.subtract(paid));
            debts.add(new Debt(source.table(), sourceId, partyId, supplier, date,
                    total, paid, outstanding, java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(row))));
        }
        for (Source source : sources) {
            if (source.table().equals("clientediariototal") || source.table().equals("proveedordiariototal")) {
                // Zero contributes nothing. Nonzero summaries require a source-bound statement
                // proving party, closing date and an exhaustive identical payment-state cohort.
                if (decimal(source.values(), "Total").signum() != 0) evidence.reconcile(source, debts);
            }
        }
        evidence.finish();
        return List.copyOf(debts);
    }

    static BigDecimal exactMoney(BigDecimal amount) {
        try {
            BigDecimal value = amount.setScale(2, RoundingMode.UNNECESSARY);
            require(value.precision() <= 19, "DEBT_PRECISION_REQUIRES_DECISION");
            return value;
        } catch (ArithmeticException e) { throw new IllegalArgumentException("DEBT_PRECISION_REQUIRES_DECISION"); }
    }

    private static BigDecimal decimal(Map<String, String> row, String key) {
        try { return new BigDecimal(row.get(key)); }
        catch (RuntimeException e) { throw new IllegalArgumentException("DEBT_AMOUNT_REQUIRED"); }
    }
    private static String identity(Map<String, String> row, String key) {
        String value = normalize(row.get(key));
        require(!value.isEmpty() && !value.equals("0") && value.matches("[0-9]+"), "DEBT_IDENTITY_REQUIRED");
        return value;
    }
    static String normalize(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.matches("[0-9]+") ? new java.math.BigInteger(trimmed).toString() : trimmed;
    }
    private static void require(boolean condition, String code) {
        if (!condition) throw new IllegalArgumentException(code);
    }
}
