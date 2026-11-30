package com.tpverp.tools.migration;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Aggregate-only result of inspecting master data. It deliberately cannot carry
 * source paths, source labels, credentials, business names or row values.
 */
public record MasterDataDryRunReport(
        Map<MasterDataEntityCode, Long> rowCounts,
        Map<MasterDataFindingCode, Long> findingCounts) {

    public MasterDataDryRunReport {
        rowCounts = immutableCounts(MasterDataEntityCode.class, rowCounts);
        findingCounts = immutableCounts(MasterDataFindingCode.class, findingCounts);
    }

    public long rowCount(MasterDataEntityCode code) {
        return rowCounts.get(code);
    }

    public long findingCount(MasterDataFindingCode code) {
        return findingCounts.get(code);
    }

    private static <E extends Enum<E>> Map<E, Long> immutableCounts(
            Class<E> enumType, Map<E, Long> suppliedCounts) {
        if (suppliedCounts == null) {
            throw new IllegalArgumentException("MASTER_DATA_COUNTS_REQUIRED");
        }
        var counts = new EnumMap<E, Long>(enumType);
        for (E code : enumType.getEnumConstants()) {
            Long count = suppliedCounts.getOrDefault(code, 0L);
            if (count == null || count < 0) {
                throw new IllegalArgumentException("MASTER_DATA_COUNT_INVALID");
            }
            counts.put(code, count);
        }
        return Collections.unmodifiableMap(counts);
    }
}
