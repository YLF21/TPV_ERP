package com.tpverp.tools.migration;

import java.util.Arrays;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/** Optional, plan-bound fallback for a customer's empty primary fiscal country. */
final class DesktopCustomerCountryConversion {
    private DesktopCustomerCountryConversion() {}

    static String read(JsonNode plan) {
        JsonNode conversions = plan == null ? null : plan.get("conversions");
        if (conversions == null || conversions.isNull()) return null;
        DesktopMigrationTransform.require(conversions.isObject(), "PLAN_CONVERSIONS_INVALID");
        for (var entry : conversions.properties())
            DesktopMigrationTransform.require("customerDefaultCountry".equals(entry.getKey()), "PLAN_CONVERSIONS_INVALID");
        JsonNode selected = conversions.get("customerDefaultCountry");
        if (selected == null || selected.isNull()) return null;
        DesktopMigrationTransform.require(selected.isTextual(), "PLAN_CUSTOMER_DEFAULT_COUNTRY_INVALID");
        String country = selected.asText();
        if (country.isEmpty()) return null;
        DesktopMigrationTransform.require(country.matches("[A-Z]{2}")
                && Arrays.asList(Locale.getISOCountries()).contains(country), "PLAN_CUSTOMER_DEFAULT_COUNTRY_INVALID");
        return country;
    }
}
