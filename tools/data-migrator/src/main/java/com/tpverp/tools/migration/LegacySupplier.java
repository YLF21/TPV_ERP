package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

public record LegacySupplier(
        String id,
        Optional<String> spanishName,
        Optional<String> chineseName,
        Optional<String> fiscalIdentifier,
        Optional<String> vatIdentifier,
        Optional<String> address,
        Optional<String> postalCode,
        Optional<String> city,
        Optional<String> province,
        Optional<String> country,
        Optional<String> countryCode,
        Optional<String> contactPerson,
        String genderCode,
        Optional<LocalDate> birthday,
        Optional<String> primaryPhone,
        Optional<String> secondaryPhone,
        Optional<String> fax,
        Optional<String> email,
        Optional<String> web,
        Optional<String> instantMessaging,
        String vatClassCode,
        String vatRuleCode,
        BigDecimal invoicePercentage,
        BigDecimal invoiceDiscount,
        Optional<String> bankAccount,
        boolean invoiceRequired,
        boolean automaticDocumentEmail,
        BigDecimal discount,
        BigDecimal extraDiscount,
        BigDecimal maximumOverdraft,
        boolean member,
        Optional<String> memberCardId,
        String categoryId,
        String agentId,
        String carrierId,
        String transportModeId,
        BigDecimal shippingCost,
        boolean foreignParty,
        boolean loginEnabled,
        boolean blocked,
        Optional<String> notes) {
}
