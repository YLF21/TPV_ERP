package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopMigrationTransform.require;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared, read-only preflight for both simulation and the transactional writer. */
final class DesktopPartyImportSafety {
    private final Map<String, DesktopMigrationTransform.Preview> parties = new LinkedHashMap<>();
    private final Map<String, String> owners = new LinkedHashMap<>();
    private final Map<String, List<Address>> books = new LinkedHashMap<>();
    private final List<String> issues = new ArrayList<>();
    private final Map<String, List<String>> rowIssues = new LinkedHashMap<>();
    private String customerDefaultCountry;
    private String currentRow;

    static DesktopPartyImportSafety inspect(DesktopMigrationSession session, JsonNode plan,
            DesktopPartyReviews reviews, DesktopPartyOmissions omissions) {
        var result = new DesktopPartyImportSafety();
        result.customerDefaultCountry = DesktopCustomerCountryConversion.read(plan);
        // Validate every selected row, including branches and excluded masters, before any insert.
        var expectedRows = new java.util.LinkedHashSet<String>();
        if (plan != null) for (JsonNode rule : plan.path("rules")) if (DesktopAddressFieldOmission.TYPE.equals(rule.path("type").asText()))
            expectedRows.add(rule.path("selection").path("rowIds").get(0).asText());
        for (String table : DesktopAddressFieldOmission.TABLES) if (expectedRows.stream().anyMatch(id -> id.startsWith(table + ":")))
            session.forEachTable(table, plan, row -> {
                if (!expectedRows.remove(row.sourceRowId())) return;
                result.currentRow = row.sourceRowId();
                result.check(!omissions.excludesRow(row.sourceRowId()) && !omissions.excludes(table.replace("sucursal", ""), text(row.result(), "EmpresaID")), "ADDRESS_OMISSION_ROW_EXCLUDED");
                row.issues().stream().filter(issue -> "BLOCKING".equals(issue.severity())).forEach(issue -> result.check(false, issue.code()));
            });
        for (String missing : expectedRows) { result.currentRow = missing; result.check(false, "ADDRESS_OMISSION_ROW_MISSING"); }
        for (String role : List.of("cliente", "proveedor")) session.forEachTable(role, plan, row -> {
            if (omissions.excludesRow(row.sourceRowId())) return;
            result.currentRow = row.sourceRowId();
            result.parties.put(row.sourceRowId(), row);
            var review = reviews == null ? null : reviews.reviewForRow(row.sourceRowId());
            String owner = review == null ? row.sourceRowId() : review.primary();
            String sourceId = text(row.result(), "EmpresaID");
            result.check(result.owners.putIfAbsent(role + ":" + sourceId, owner) == null, "PARTY_SOURCE_ID_DUPLICATE");
            result.books.computeIfAbsent(owner, ignored -> new ArrayList<>());
        });
        // The native book's first entry is its operational default, irrespective of source order.
        result.books.forEach((owner, book) -> {
            result.currentRow = owner;
            var primary = result.parties.get(owner);
            result.check(primary != null, "PARTY_REVIEW_PRIMARY_UNRESOLVED");
            if (primary != null) result.add(owner, address(primary, false));
        });
        var cards = new LinkedHashMap<String, String>();
        var groupCards = new LinkedHashMap<String, String>();
        result.parties.forEach((rowId, row) -> {
            result.currentRow = rowId;
            String role = rowId.substring(0, rowId.indexOf(':'));
            String owner = result.owners.get(role + ":" + text(row.result(), "EmpresaID"));
            result.add(owner, address(row, false));
            var primary = result.parties.get(owner);
            if (primary != null && !owner.equals(rowId)) {
                for (String field : List.of("Descuento", "DescuentoExtra", "FacturaDescuento", "FacturaPorcentaje", "MaxSobregiro", "ReglaIVA", "IVAClase", "Bloqueado"))
                    result.check(equivalent(row.result(), primary.result(), field), "PARTY_REVIEW_ECONOMIC_STATE_CONFLICT");
            }
            if ("cliente".equals(role)) {
                String card = text(row.result(), "TarjetaSocioID");
                if (card != null) {
                    String existing = cards.putIfAbsent(card.toUpperCase(Locale.ROOT), owner);
                    result.check(existing == null || existing.equals(owner), "PARTY_MEMBERSHIP_CARD_COLLISION");
                    if(existing != null && !existing.equals(owner)) {
                        result.currentRow=existing; result.check(false,"PARTY_MEMBERSHIP_CARD_COLLISION"); result.currentRow=owner;
                    }
                    String other = groupCards.putIfAbsent(owner, card.toUpperCase(Locale.ROOT));
                    result.check(other == null || other.equals(card.toUpperCase(Locale.ROOT)), "PARTY_REVIEW_MEMBERSHIP_CONFLICT");
                }
            }
        });
        for (String role : List.of("cliente", "proveedor")) session.forEachTable(role + "sucursal", plan, row -> {
            String sourceId = text(row.result(), "EmpresaID");
            if (omissions.excludes(role, sourceId)) return;
            String owner = result.owners.get(role + ":" + sourceId);
            result.currentRow = owner == null ? row.sourceRowId() : owner;
            result.check(owner != null, "PARTY_ADDRESS_OWNER_UNRESOLVED");
            if (owner != null) result.add(owner, address(row, true));
        });
        var nonzeroBalances = new LinkedHashMap<String, Integer>();
        session.forEachTable("punto", plan, row -> {
            String customer = text(row.result(), "targetLoyaltyCustomerId");
            String balance = text(row.result(), "targetLoyaltyBalance");
            if (customer == null || balance == null) return; // Normal conversion validation reports missing mappings.
            String owner = result.owners.get("cliente:" + customer);
            result.currentRow = owner == null ? row.sourceRowId() : owner;
            if (owner != null && new BigDecimal(balance).signum() != 0)
                result.check(nonzeroBalances.merge(owner, 1, Integer::sum) <= 1, "PARTY_REVIEW_LOYALTY_BALANCE_CONFLICT");
        });
        return result;
    }

    List<String> issues() { return List.copyOf(issues); }
    Map<String,List<String>> rowIssues() { return java.util.Collections.unmodifiableMap(rowIssues); }
    List<String> issuesForRows(java.util.Collection<String> rowIds) {
        var selected = new java.util.LinkedHashSet<>(rowIds);
        for (String rowId : rowIds) {
            var row=parties.get(rowId);
            if(row!=null)selected.add(owners.get(rowId.substring(0,rowId.indexOf(':'))+":"+text(row.result(),"EmpresaID")));
        }
        return selected.stream().flatMap(row->rowIssues.getOrDefault(row,List.of()).stream()).distinct().toList();
    }
    void requireSafe() { require(issues.isEmpty(), issues.isEmpty() ? "PARTY_REVIEW_UNSAFE" : issues.getFirst()); }
    DesktopMigrationTransform.Preview primary(String role, String sourceId) { return parties.get(owners.get(role + ":" + sourceId)); }

    String addressesJson(String rowId, UUID migration, UUID target) {
        List<Address> book = books.get(rowId);
        require(book != null && !book.isEmpty(), "PARTY_ADDRESS_BOOK_MISSING");
        var entries = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < book.size(); i++) {
            Address value = book.get(i);
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", i == 0 ? target : MigrationImportSql.id(migration, "PARTY_ADDRESS", rowId + ":" + i));
            Map<String, String> address = value.address;
            if (i == 0 && customerDefaultApplies(rowId)) {
                address = new LinkedHashMap<>(address);
                address.put("country", customerDefaultCountry);
            }
            entry.put("address", address); entry.put("phone", value.phone);
            entry.put("email", value.email); entry.put("notes", value.notes); entries.add(entry);
        }
        return JsonMapper.builder().build().writeValueAsString(entries);
    }

    int addressCount(String rowId) { return books.get(rowId).size(); }
    String defaultCountry(String rowId) { return books.get(rowId).getFirst().address.get("country"); }
    String customerCountry(String rowId) {
        return customerDefaultApplies(rowId) ? customerDefaultCountry : defaultCountry(rowId);
    }
    long customerDefaultCountryAssignments() {
        return books.keySet().stream().filter(this::customerDefaultApplies).count();
    }
    private boolean customerDefaultApplies(String rowId) {
        return customerDefaultCountry != null && rowId.startsWith("cliente:")
                && books.containsKey(rowId) && books.get(rowId).getFirst().countryResolved
                && books.get(rowId).getFirst().address.get("country") == null;
    }
    String defaultNotes(String rowId) { return books.get(rowId).getFirst().notes; }

    private void add(String owner, Address value) {
        currentRow = owner;
        var book = books.get(owner);
        if (!book.contains(value)) book.add(value); // Exact complete tuple only: no lossy street-only deduplication.
        check(book.size() <= 50, "PARTY_ADDRESS_BOOK_LIMIT_EXCEEDED");
        int[] limits = {255,16,128,128,2}; int index = 0;
        for (String part : value.address.values()) { int limit=limits[index++]; check(fits(part, limit), "PARTY_ADDRESS_VALUE_TOO_LONG"); }
        check(fits(value.phone, 64), "PARTY_ADDRESS_VALUE_TOO_LONG");
        check(fits(value.email, 320), "PARTY_ADDRESS_VALUE_TOO_LONG");
        check(fits(value.notes, 65536), "PARTY_ADDRESS_VALUE_TOO_LONG");
        check(value.countryResolved, "PARTY_ADDRESS_COUNTRY_UNRESOLVED");
    }

    private void check(boolean condition, String code) {
        if (condition) return;
        if (!issues.contains(code)) issues.add(code);
        var values=rowIssues.computeIfAbsent(currentRow,ignored->new ArrayList<>());
        if(!values.contains(code))values.add(code);
    }

    private static Address address(DesktopMigrationTransform.Preview row, boolean branch) {
        Map<String,String> value = row.result();
        boolean countryOmitted = DesktopAddressFieldOmission.omittedCountry(row);
        var address = new LinkedHashMap<String,String>();
        address.put("address", mapped(value,"targetAddress","Domicilio"));
        address.put("postalCode", mapped(value,"targetPostalCode","CodigoPostal"));
        address.put("city", mapped(value,"targetCity","Poblacion"));
        address.put("province", mapped(value,"targetProvince","Provincia"));
        String country = mapped(value,"targetCountry","CountryID");
        String countryName = countryOmitted ? null : text(value,"Pais");
        if (country == null && countryName != null) country = isoCountry(countryName);
        address.put("country", country != null && country.matches("[A-Za-z]{2}") ? country.toUpperCase(Locale.ROOT) : null);
        var notes = new StringBuilder(Objects.toString(mapped(value,"targetComments","Observacion"), ""));
        // Labels and secondary contact information remain visible within the native address entry.
        for (String field : value.containsKey("targetComments") ? List.<String>of() : branch ? List.of("NombreES","NombreCN","PersonaContacto","Telefono2","Fax","Web","IM","Pais")
                : List.of("NombreCN","Telefono2","Fax","Web","IM","Pais","PersonaContacto","BancoCuentaNo","DescuentoExtra","FacturaDescuento","ReglaIVA","IVAClase","TarjetaSocioID")) {
            String part = text(value,field);
            if (countryOmitted && "Pais".equals(field)) continue;
            if (part != null) notes.append("\nMigracion de datos - ").append(field).append(": ").append(part);
        }
        if (!branch) for (String field : List.of("CIF", "NumeroIVA")) {
            String original = row.source().get(field);
            if (original != null && !original.isBlank())
                notes.append("\nMigracion de datos - ").append(field).append(" original: ").append(original);
        }
        boolean resolved = country == null ? countryName == null : country.matches("[A-Za-z]{2}");
        return new Address(address,mapped(value,"targetPhone","Telefono"),mapped(value,"targetEmail","Email"),notes.isEmpty()?null:notes.toString().strip(),resolved);
    }

    private static boolean equivalent(Map<String,String> one, Map<String,String> two, String field) {
        String a = text(one,field), b = text(two,field);
        if (Objects.equals(a,b)) return true;
        try { return new BigDecimal(a == null ? "0" : a).compareTo(new BigDecimal(b == null ? "0" : b)) == 0; }
        catch (NumberFormatException e) { return false; }
    }
    static String isoCountry(String name) {
        if(name.matches("[A-Za-z]{2}"))return name.toUpperCase(Locale.ROOT);
        String found=null;
        for(String iso:Locale.getISOCountries()) {
            var locale=Locale.of("",iso);
            if(List.of(locale.getDisplayCountry(Locale.of("es")),locale.getDisplayCountry(Locale.ENGLISH),locale.getDisplayCountry(Locale.CHINESE))
                    .stream().anyMatch(label->label.equalsIgnoreCase(name))) {
                if(found!=null&&!found.equals(iso))return null;
                found=iso;
            }
        }
        return found;
    }
    private static String mapped(Map<String,String> row,String target,String source) { return text(row,row.containsKey(target)?target:source); }
    private static boolean fits(String value, int limit) { return value == null || value.codePointCount(0,value.length()) <= limit; }
    private static String text(Map<String,String> row,String key) { String s=row.get(key); return s==null||s.isBlank()?null:s.strip(); }
    private record Address(Map<String,String> address,String phone,String email,String notes,boolean countryResolved) {}
}
