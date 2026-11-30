package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Aggregate-only result for state that could affect debt, vouchers, loyalty,
 * cash summaries or stock. It deliberately cannot carry row-level data.
 */
public record OperationalStateDryRunReport(
        Map<OperationalStateEntityCode, Long> rowCounts,
        Map<OperationalStateFindingCode, Long> findingCounts,
        Map<OperationalStateAmountCode, BigDecimal> amountTotals) {

    public OperationalStateDryRunReport {
        rowCounts = immutableCounts(OperationalStateEntityCode.class, rowCounts);
        findingCounts = immutableCounts(OperationalStateFindingCode.class, findingCounts);
        amountTotals = immutableAmounts(amountTotals);
    }

    public long rowCount(OperationalStateEntityCode code) {
        return rowCounts.get(code);
    }

    public long findingCount(OperationalStateFindingCode code) {
        return findingCounts.get(code);
    }

    public BigDecimal amountTotal(OperationalStateAmountCode code) {
        return amountTotals.get(code);
    }

    private static <E extends Enum<E>> Map<E, Long> immutableCounts(
            Class<E> enumType, Map<E, Long> suppliedCounts) {
        if (suppliedCounts == null) {
            throw new IllegalArgumentException("OPERATIONAL_STATE_COUNTS_REQUIRED");
        }
        var counts = new EnumMap<E, Long>(enumType);
        for (E code : enumType.getEnumConstants()) {
            Long count = suppliedCounts.getOrDefault(code, 0L);
            if (count == null || count < 0) {
                throw new IllegalArgumentException("OPERATIONAL_STATE_COUNT_INVALID");
            }
            counts.put(code, count);
        }
        return Collections.unmodifiableMap(counts);
    }

    private static Map<OperationalStateAmountCode, BigDecimal> immutableAmounts(
            Map<OperationalStateAmountCode, BigDecimal> suppliedAmounts) {
        if (suppliedAmounts == null) {
            throw new IllegalArgumentException("OPERATIONAL_STATE_AMOUNTS_REQUIRED");
        }
        var amounts = new EnumMap<OperationalStateAmountCode, BigDecimal>(
                OperationalStateAmountCode.class);
        for (OperationalStateAmountCode code : OperationalStateAmountCode.values()) {
            BigDecimal amount = suppliedAmounts.getOrDefault(code, BigDecimal.ZERO);
            if (amount == null) {
                throw new IllegalArgumentException("OPERATIONAL_STATE_AMOUNT_INVALID");
            }
            amounts.put(code, amount);
        }
        return Collections.unmodifiableMap(amounts);
    }
}
