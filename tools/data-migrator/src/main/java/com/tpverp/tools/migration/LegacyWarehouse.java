package com.tpverp.tools.migration;

import java.util.Optional;

public record LegacyWarehouse(
        String id,
        Optional<String> spanishName,
        Optional<String> chineseName,
        boolean branchOnly,
        boolean blocked,
        Optional<String> notes) {
}
