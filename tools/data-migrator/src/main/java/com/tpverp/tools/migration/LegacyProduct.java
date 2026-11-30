package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

public record LegacyProduct(
        String id,
        Optional<String> barcode,
        Optional<String> multipleBarcodes,
        Optional<String> spanishName,
        Optional<String> chineseName,
        Optional<String> description,
        BigDecimal retailPrice,
        BigDecimal deliveryPrice,
        BigDecimal memberPrice,
        BigDecimal wholesalePrice,
        BigDecimal invoicePrice,
        BigDecimal internetPrice,
        BigDecimal friendPrice,
        BigDecimal specialPrice,
        BigDecimal offerPrice,
        BigDecimal purchasePrice,
        BigDecimal quantityPerUnit,
        BigDecimal secondaryQuantityPerUnit,
        BigDecimal volumeWeight,
        String unitRuleId,
        Optional<String> categoryId,
        Optional<String> unitName,
        Optional<LocalDate> purchasePriceDate,
        BigDecimal discount,
        BigDecimal invoicePercentage,
        Optional<LocalDate> expirationDate,
        Optional<String> supplierId,
        boolean offer,
        boolean privateProduct,
        boolean quantityPricing,
        boolean quantityDiscount,
        BigDecimal minimumStock,
        BigDecimal maximumStock,
        boolean recommended,
        boolean discountChangeForbidden,
        boolean blocked,
        Optional<String> notes) {
}
