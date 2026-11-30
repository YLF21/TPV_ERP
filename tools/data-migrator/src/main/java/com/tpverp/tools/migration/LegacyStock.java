package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Optional;

public record LegacyStock(
        String warehouseId,
        String productId,
        int propertyCount,
        Optional<String> firstPropertyId,
        Optional<String> secondPropertyId,
        BigDecimal quantity,
        Optional<String> warehouseLocation,
        Optional<String> shelfLocation,
        BigDecimal minimumStock,
        BigDecimal maximumStock) {
}
