package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Optional;

public record LegacyProductCategory(
        String id,
        String parentId,
        Optional<String> spanishName,
        Optional<String> chineseName,
        Optional<String> taxTypeId,
        BigDecimal discount,
        BigDecimal invoicePercentage,
        String unitRuleId,
        Optional<String> unitName,
        boolean countProfit,
        boolean countVolumeWeight,
        boolean stockBlocked,
        boolean serialNumberRequired,
        boolean discountChangeForbidden,
        boolean customerInvisible,
        boolean offer,
        boolean privateProduct,
        String productTypeId,
        boolean blocked,
        Optional<String> notes) {
}
