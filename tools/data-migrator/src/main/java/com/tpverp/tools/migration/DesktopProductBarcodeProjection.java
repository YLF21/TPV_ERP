package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** One post-mapping inventory per plan. Never changes source rows or the technician's plan. */
final class DesktopProductBarcodeProjection {
    static final String CODE = "SHARED_PRODUCT_BARCODE_OMITTED";
    private final Set<String> omittedRows;
    private final long groups;

    private DesktopProductBarcodeProjection(Set<String> omittedRows, long groups) {
        this.omittedRows = Set.copyOf(omittedRows);
        this.groups = groups;
    }

    static DesktopProductBarcodeProjection inspect(Consumer<Consumer<DesktopMigrationTransform.Preview>> scan) {
        Map<String, Integer> primaries = new HashMap<>();
        Map<String, List<Candidate>> bars = new HashMap<>();
        scan.accept(row -> {
            String primary = normal(row.result().get("targetCode"));
            String barcode = normal(row.result().get("targetBarcode"));
            if (!primary.isEmpty()) primaries.merge(primary, 1, Integer::sum);
            if (!barcode.isEmpty()) bars.computeIfAbsent(barcode, ignored -> new ArrayList<>())
                    .add(new Candidate(row.sourceRowId(), primary));
        });
        Set<String> omitted = new HashSet<>();
        long groups = 0;
        for (var group : bars.entrySet()) {
            // Never conceal a primary/primary or barcode/primary collision, even on the same row.
            if (group.getValue().size() < 2 || primaries.containsKey(group.getKey())
                    || group.getValue().stream().anyMatch(row -> row.primary().isEmpty()
                        || primaries.getOrDefault(row.primary(), 0) != 1)) continue;
            group.getValue().forEach(row -> omitted.add(row.rowId()));
            groups++;
        }
        return new DesktopProductBarcodeProjection(omitted, groups);
    }

    long groups() { return groups; }

    DesktopMigrationTransform.Preview apply(DesktopMigrationTransform.Preview row) {
        if (!omittedRows.contains(row.sourceRowId())) return row;
        var result = new LinkedHashMap<>(row.result());
        String before = result.put("targetBarcode", null);
        var changes = new ArrayList<>(row.changes());
        changes.add(new DesktopMigrationTransform.Change("targetBarcode", before, null, CODE));
        var issues = new ArrayList<>(row.issues());
        issues.add(new DesktopMigrationTransform.Issue(CODE, "WARNING", "targetBarcode"));
        return new DesktopMigrationTransform.Preview(row.sourceRowId(), row.source(), result, changes, issues);
    }

    private static String normal(String value) { return value == null ? "" : value.strip().toUpperCase(Locale.ROOT); }
    private record Candidate(String rowId, String primary) {}
}
