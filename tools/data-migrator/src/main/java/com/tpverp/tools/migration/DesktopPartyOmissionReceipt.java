package com.tpverp.tools.migration;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Only the aggregate, non-identifying projection belongs in a durable receipt. */
final class DesktopPartyOmissionReceipt {
    private DesktopPartyOmissionReceipt() {}
    static Map<String,Object> read(JsonNode input) {
        if (input.isMissingNode() || input.isObject() && input.isEmpty()) return Map.of();
        var keys = new java.util.HashSet<>(Set.of("status","customers","suppliers","supplierContacts","productSupplierLinks","evidenceSha256"));
        if (input.has("historyOnlyCustomers")) keys.add("historyOnlyCustomers");
        if (!input.isObject() || !keys.equals(Set.copyOf(input.propertyNames())) || !"SOLO_ORIGEN".equals(input.path("status").asText()))
            throw new IllegalArgumentException("PARTY_OMISSION_RECEIPT_INVALID");
        var out = new LinkedHashMap<String,Object>();
        out.put("status","SOLO_ORIGEN");
        for (String key : java.util.List.of("customers","suppliers","supplierContacts","productSupplierLinks")) {
            var count = input.path(key);
            if (!count.isIntegralNumber() || !count.canConvertToLong() || count.asLong()<0 || count.asLong()>9007199254740991L)
                throw new IllegalArgumentException("PARTY_OMISSION_RECEIPT_INVALID");
            out.put(key,count.asLong());
        }
        if (input.has("historyOnlyCustomers")) {
            var count = input.path("historyOnlyCustomers");
            if (!count.isIntegralNumber() || !count.canConvertToLong() || count.asLong() <= 0
                    || count.asLong() > (long) out.get("customers"))
                throw new IllegalArgumentException("PARTY_OMISSION_RECEIPT_INVALID");
            out.put("historyOnlyCustomers", count.asLong());
        }
        String hash=input.path("evidenceSha256").asText("");
        if (!hash.matches("[0-9a-fA-F]{64}") || ((long)out.get("customers")==0 && (long)out.get("suppliers")==0)
                || ((long)out.get("suppliers")==0 && ((long)out.get("supplierContacts")!=0 || (long)out.get("productSupplierLinks")!=0)))
            throw new IllegalArgumentException("PARTY_OMISSION_RECEIPT_INVALID");
        out.put("evidenceSha256",hash);
        return Map.copyOf(out);
    }
}
