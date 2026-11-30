package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Optional;

public record LegacyVatType(
        String id,
        Optional<String> name,
        BigDecimal rate,
        BigDecimal surchargeRate,
        boolean blocked,
        Optional<String> notes) {
}
