package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Aggregate-only result. Its type deliberately cannot carry paths, source
 * labels, credentials, party names, document numbers or row values.
 */
public record HistoricalDocumentDryRunReport(
        Map<HistoricalDocumentEntityCode, Long> rowCounts,
        Map<HistoricalDocumentRelationCode, Long> relationCounts,
        Map<HistoricalDocumentRepresentationCode, Long> representationCounts,
        Map<HistoricalDocumentFindingCode, Long> findingCounts,
        Map<HistoricalDocumentAmountCode, BigDecimal> totals) {

    public HistoricalDocumentDryRunReport {
        rowCounts = immutableCounts(HistoricalDocumentEntityCode.class, rowCounts);
        relationCounts = immutableCounts(HistoricalDocumentRelationCode.class, relationCounts);
        representationCounts = immutableCounts(
                HistoricalDocumentRepresentationCode.class, representationCounts);
        findingCounts = immutableCounts(HistoricalDocumentFindingCode.class, findingCounts);
        totals = immutableTotals(totals);
    }

    public long rowCount(HistoricalDocumentEntityCode code) {
        return rowCounts.get(code);
    }

    public long relationCount(HistoricalDocumentRelationCode code) {
        return relationCounts.get(code);
    }

    public long representationCount(HistoricalDocumentRepresentationCode code) {
        return representationCounts.get(code);
    }

    public long findingCount(HistoricalDocumentFindingCode code) {
        return findingCounts.get(code);
    }

    public BigDecimal total(HistoricalDocumentAmountCode code) {
        return totals.get(code);
    }

    private static <E extends Enum<E>> Map<E, Long> immutableCounts(
            Class<E> enumType, Map<E, Long> suppliedCounts) {
        if (suppliedCounts == null) {
            throw new IllegalArgumentException("HISTORICAL_COUNTS_REQUIRED");
        }
        var counts = new EnumMap<E, Long>(enumType);
        for (E code : enumType.getEnumConstants()) {
            Long count = suppliedCounts.getOrDefault(code, 0L);
            if (count == null || count < 0) {
                throw new IllegalArgumentException("HISTORICAL_COUNT_INVALID");
            }
            counts.put(code, count);
        }
        return Collections.unmodifiableMap(counts);
    }

    private static Map<HistoricalDocumentAmountCode, BigDecimal> immutableTotals(
            Map<HistoricalDocumentAmountCode, BigDecimal> suppliedTotals) {
        if (suppliedTotals == null) {
            throw new IllegalArgumentException("HISTORICAL_TOTALS_REQUIRED");
        }
        var totals = new EnumMap<HistoricalDocumentAmountCode, BigDecimal>(
                HistoricalDocumentAmountCode.class);
        for (HistoricalDocumentAmountCode code : HistoricalDocumentAmountCode.values()) {
            BigDecimal total = suppliedTotals.getOrDefault(code, BigDecimal.ZERO);
            if (total == null) {
                throw new IllegalArgumentException("HISTORICAL_TOTAL_INVALID");
            }
            totals.put(code, total);
        }
        return Collections.unmodifiableMap(totals);
    }
}
