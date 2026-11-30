package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Copy-bound fiscal decisions; cross-group customer merges require an explicit source-anchored destination. */
public final class DesktopPartyReviews {
    private static final List<String> ROLES = List.of("cliente", "proveedor");
    private static final Set<String> TYPES = Set.of("DNI", "NIF", "CIF", "NIE", "PASAPORTE", "OTRO");
    private static final int MAX_ROWS = 100000;
    private static final int MAX_GROUP = 500;
    private static final Map<DesktopMigrationSession, Evidence> EVIDENCE = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private final Map<String, Decision> decisions = new LinkedHashMap<>();
    private final Set<String> reviewedIdentities = new LinkedHashSet<>();
    private final List<Map<String, Object>> cases = new ArrayList<>();
    private final List<Map<String, Object>> mergeTargets = new ArrayList<>();

    public record Decision(String primary, List<String> members, String legalName, String documentType, String documentNumber) {
        public Decision { members = List.copyOf(members); }
    }

    private DesktopPartyReviews() {}
    static void release(DesktopMigrationSession session) { EVIDENCE.remove(session); }

    /** Shape validation is safe to call from validatePlan; it never reads the session or calls planSha256. */
    public static void validateShape(JsonNode plan) {
        if (plan == null || !plan.has("partyReviews")) return;
        JsonNode reviews = plan.path("partyReviews");
        require(reviews.isArray() && reviews.size() <= MAX_ROWS, "PLAN_PARTY_REVIEWS_INVALID");
        Set<String> claimed = new LinkedHashSet<>();
        for (JsonNode review : reviews) {
            require(review.isObject(), "PLAN_PARTY_REVIEW_INVALID");
            review.properties().forEach(field -> require(Set.of("primary", "members", "legalName", "documentType", "documentNumber", "mergeIntoExisting")
                    .contains(field.getKey()), "PLAN_PARTY_REVIEW_FIELD_INVALID"));
            if (review.has("mergeIntoExisting")) require(review.path("mergeIntoExisting").isBoolean()
                    && review.path("mergeIntoExisting").asBoolean(), "PLAN_PARTY_REVIEW_MERGE_FLAG_INVALID");
            boolean merge = review.path("mergeIntoExisting").asBoolean(false);
            String primary = string(review, "primary", 64);
            require(primary.matches("(cliente|proveedor):[1-9][0-9]{0,15}"), "PLAN_PARTY_REVIEW_ROW_INVALID");
            String role = role(primary);
            require(!merge || "cliente".equals(role), "PLAN_PARTY_REVIEW_MERGE_CUSTOMER_ONLY");
            require(review.path("members").isArray() && !review.path("members").isEmpty()
                    && review.path("members").size() <= MAX_GROUP, "PLAN_PARTY_REVIEW_MEMBERS_INVALID");
            Set<String> members = new LinkedHashSet<>();
            for (JsonNode node : review.path("members")) {
                require(node.isTextual() && node.asText().matches(role + ":[1-9][0-9]{0,15}"), "PLAN_PARTY_REVIEW_ROLE_INVALID");
                require(members.add(node.asText()) && claimed.add(node.asText()), "PLAN_PARTY_REVIEW_MEMBER_DUPLICATE");
            }
            require(members.contains(primary), "PLAN_PARTY_REVIEW_PRIMARY_INVALID");
            require(!merge || members.size() > 1, "PLAN_PARTY_REVIEW_MERGE_MEMBERS_INVALID");
            string(review, "legalName", 255);
            String type = string(review, "documentType", 16);
            require(TYPES.contains(type) && (!"proveedor".equals(role) || !"DNI".equals(type)), "PARTY_DOCUMENT_TYPE_INVALID");
            String number = string(review, "documentNumber", 64);
            require(validFiscal(role, type, merge ? originalKey(number) : number), "PARTY_DOCUMENT_NUMBER_INVALID");
            require(!merge || Set.of("DNI", "NIF", "CIF", "NIE").contains(type), "PLAN_PARTY_REVIEW_MERGE_FISCAL_REQUIRED");
        }
    }

    public static DesktopPartyReviews inspect(DesktopMigrationSession session, JsonNode plan) {
        if (plan != null) session.planSha256(plan);
        validateShape(plan);
        DesktopPartyOmissions omissions = DesktopPartyOmissions.inspect(session, plan);
        DesktopPartyReviews result = new DesktopPartyReviews();
        Map<String, Party> parties = new LinkedHashMap<>();
        Map<String, List<Party>> groups = new LinkedHashMap<>();
        Map<String, List<Party>> identities = new HashMap<>();
        Set<Long> reservedCustomers = new LinkedHashSet<>(DesktopPartyOmissions.readTypoCustomers(plan));
        reservedCustomers.addAll(DesktopPartyOmissions.readHistoryOnlyCustomers(plan));
        Map<String, List<Party>> originalGroups = new LinkedHashMap<>();
        for (String role : ROLES) session.forEachTable(role, plan, row -> {
            boolean reserved = "cliente".equals(role) && reservedCustomers.contains(ordinal(row.sourceRowId()));
            if (omissions.excludesRow(row.sourceRowId()) && !reserved) return;
            require(parties.size() < MAX_ROWS, "PARTY_REVIEW_ROW_LIMIT_EXCEEDED");
            Party party = new Party(role, row);
            originalGroups.computeIfAbsent(party.groupKey, ignored -> new ArrayList<>()).add(party);
            require(originalGroups.get(party.groupKey).size() <= MAX_GROUP, "PARTY_REVIEW_GROUP_LIMIT_EXCEEDED");
            if (reserved) return;
            parties.put(party.rowId, party);
            List<Party> group = groups.computeIfAbsent(party.groupKey, ignored -> new ArrayList<>());
            require(group.size() < MAX_GROUP, "PARTY_REVIEW_GROUP_LIMIT_EXCEEDED");
            group.add(party);
            identities.computeIfAbsent(role + ":" + party.sourceId, ignored -> new ArrayList<>()).add(party);
        });
        // Case labels belong to the original queue, not to a newly selected clean destination.
        Set<String> originalCaseKeys = new LinkedHashSet<>();
        Map<String, Long> initialDocuments = new HashMap<>();
        for (List<Party> group : originalGroups.values()) for (Party party : group)
            if (!originalKey(party.number).isEmpty()) initialDocuments.merge(party.role + ":" + originalKey(party.number), 1L, Long::sum);
        for (List<Party> group : originalGroups.values()) if (group.size() > 1 || group.stream().anyMatch(party ->
                !party.reasons().isEmpty() || initialDocuments.getOrDefault(party.role + ":" + originalKey(party.number), 0L) > 1))
            originalCaseKeys.add(group.getFirst().groupKey);
        Set<String> explicitMergeRows = new LinkedHashSet<>();
        if (plan != null) for (JsonNode review : plan.path("partyReviews")) {
            boolean merge = review.path("mergeIntoExisting").asBoolean(false);
            List<String> members = new ArrayList<>(); review.path("members").forEach(node -> members.add(node.asText()));
            Decision decision = new Decision(review.path("primary").asText(), members,
                    review.path("legalName").asText().strip(), review.path("documentType").asText(),
                    merge ? originalKey(review.path("documentNumber").asText()) : key(review.path("documentNumber").asText()));
            Party primary = parties.get(decision.primary());
            require(primary != null, "PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED");
            require(!merge || primary.anchors(decision.documentType(), decision.documentNumber()), "PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED");
            for (String member : members) {
                Party party = parties.get(member);
                require(party != null, "PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED");
                require(merge || party.groupKey.equals(primary.groupKey), "PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH");
                require(!party.sourceId.isBlank() && !"0".equals(party.sourceId)
                        && identities.get(party.role + ":" + party.sourceId).size() == 1, "PLAN_PARTY_REVIEW_SOURCE_ID_AMBIGUOUS");
                result.decisions.put(member, decision);
                if (merge) explicitMergeRows.add(member);
                result.reviewedIdentities.add(party.role + ":" + party.sourceId);
                party.type = decision.documentType(); party.number = decision.documentNumber();
                party.legalName = decision.legalName(); party.owner = decision.primary();
            }
        }
        // No type prefix: separators and type aliases must not conceal an effective fiscal collision.
        Map<String, Set<String>> effective = new HashMap<>();
        for (Party party : parties.values()) if (!originalKey(party.number).isEmpty())
            effective.computeIfAbsent(party.role + ":" + originalKey(party.number), ignored -> new LinkedHashSet<>()).add(party.owner);
        for (Party party : parties.values()) {
            boolean collision = !originalKey(party.number).isEmpty() && effective.get(party.role + ":" + originalKey(party.number)).size() > 1;
            require(!collision || !result.decisions.containsKey(party.rowId), "PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION");
            party.effectiveCollision = collision;
        }
        Map<String, List<String>> ownerMembers = new LinkedHashMap<>();
        parties.values().forEach(party -> ownerMembers.computeIfAbsent(party.owner, ignored -> new ArrayList<>()).add(party.rowId));
        for (Party party : parties.values()) if (party.rowId.equals(party.owner) && !party.effectiveCollision
                && party.anchors(party.type, party.number) && !party.sourceId.isBlank() && !"0".equals(party.sourceId)
                && identities.get(party.role + ":" + party.sourceId).size() == 1)
            result.mergeTargets.add(Map.of("primary", party.rowId, "members", List.copyOf(ownerMembers.get(party.owner)),
                    "legalName", text(party.legalName), "documentType", party.type, "documentNumber", originalKey(party.number)));
        // Reserve case numbers before explicit typo/history-only choices; legacy omissions stay unchanged.
        Map<String, Set<String>> originalEffective = new HashMap<>();
        for (List<Party> group : originalGroups.values()) for (Party party : group) if (!key(party.number).isEmpty())
            originalEffective.computeIfAbsent(party.role + ":" + key(party.number), ignored -> new LinkedHashSet<>()).add(party.owner);
        enrich(session, identities);
        List<List<Party>> ordered = new ArrayList<>(originalGroups.values());
        ordered.sort(Comparator.<List<Party>>comparingInt(group -> group.size() > 1 ? 0 : 1)
                .thenComparingInt(group -> ROLES.indexOf(group.getFirst().role))
                .thenComparingLong(group -> ordinal(group.getFirst().rowId)));
        int caseNumber = 0;
        for (List<Party> originalGroup : ordered) {
            boolean originalCase = originalCaseKeys.contains(originalGroup.getFirst().groupKey) || originalGroup.stream().anyMatch(party ->
                    !party.reasons().isEmpty() || result.decisions.containsKey(party.rowId)
                            && !explicitMergeRows.contains(party.rowId)
                            || (!key(party.number).isEmpty() && originalEffective.get(party.role + ":" + key(party.number)).size() > 1));
            if (originalCase) caseNumber++;
            List<Party> group = groups.getOrDefault(originalGroup.getFirst().groupKey, List.of());
            if (group.isEmpty()) continue;
            Set<String> reasons = new LinkedHashSet<>();
            if (group.size() > 1) reasons.add("DUPLICATE_DOCUMENT");
            boolean reviewed = false;
            for (Party party : group) {
                reasons.addAll(party.reasons());
                reviewed |= result.decisions.containsKey(party.rowId);
            }
            if (reasons.isEmpty() && (!reviewed || !originalCase)) continue;
            boolean resolved = group.stream().allMatch(party -> party.reasons().isEmpty());
            Map<String, Object> reviewCase = new LinkedHashMap<>(Map.of(
                    "id", String.format(Locale.ROOT, "F-%02d", caseNumber),
                    "caseKey", MigrationImportSql.sha256((session.sourceSha256() + "\n" + originalGroup.getFirst().groupKey)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    "role", group.getFirst().role, "reasons", List.copyOf(reasons),
                    "members", group.stream().map(Party::view).toList(), "resolved", resolved));
            String sharedCustomerCif = sharedCustomerCif(group);
            if (sharedCustomerCif != null) reviewCase.put("sharedCustomerCif", sharedCustomerCif);
            result.cases.add(reviewCase);
        }
        return result;
    }

    public Decision reviewForRow(String sourceRowId) { return decisions.get(sourceRowId); }
    /** Exact, bounded source-copy lookup; never queries the operational database or exposes a catalogue. */
    public Map<String, Object> targets(String targetDocumentNumber) {
        require(targetDocumentNumber != null && !targetDocumentNumber.isBlank() && targetDocumentNumber.length() <= 64
                && targetDocumentNumber.codePoints().noneMatch(Character::isISOControl), "PARTY_REVIEW_TARGET_DOCUMENT_INVALID");
        String document = originalKey(targetDocumentNumber);
        require(validFiscal("cliente", "NIF", document), "PARTY_REVIEW_TARGET_DOCUMENT_INVALID");
        return Map.of("targets", mergeTargets.stream().filter(target -> document.equals(target.get("documentNumber"))).toList());
    }
    public boolean reviewed(String table, String sourceId) { return reviewedIdentities.contains(table + ":" + normalizedId(sourceId)); }
    public long unresolvedCount() { return cases.stream().filter(value -> !Boolean.TRUE.equals(value.get("resolved"))).count(); }
    public Map<String, Object> queue() { return queue(0, 100); }
    public Map<String, Object> queue(int page, int size) {
        require(page >= 0 && page <= 100000 && size > 0 && size <= 200, "PARTY_REVIEW_PAGE_INVALID");
        int from = (int) Math.min((long) page * size, cases.size());
        int to = Math.min(from + size, cases.size());
        return Map.of("cases", List.copyOf(cases.subList(from, to)), "page", page, "size", size,
                "total", cases.size(), "hasMore", to < cases.size(), "unresolved", unresolvedCount());
    }

    private static void enrich(DesktopMigrationSession session, Map<String, List<Party>> identities) {
        Evidence cached = EVIDENCE.get(session);
        if (cached != null && cached.sourceHash.equals(session.sourceSha256())) {
            cached.counts.forEach((id, count) -> identities.getOrDefault(id, List.of()).forEach(party -> party.documentCount = count));
            cached.addresses.forEach((id, addresses) -> identities.getOrDefault(id, List.of()).forEach(party -> party.addresses.addAll(addresses)));
            return;
        }
        Map<String, Long> counts = new HashMap<>();
        Map<String, Set<String>> addresses = new HashMap<>();
        for (String table : List.of("ticket", "factura", "extra", "albaran", "albaranproveedor")) {
            String role = table.equals("albaranproveedor") ? "proveedor" : "cliente";
            session.forEachTable(table, null, row -> {
                String id = first(row.source(), "EmpresaID", role.equals("cliente") ? "ClienteID" : "ProveedorID");
                String identity = role + ":" + normalizedId(id);
                // Count all referenced identities, including omitted ones, so changing the plan cannot stale the cache.
                if (!counts.containsKey(identity)) require(counts.size() < MAX_ROWS, "PARTY_REVIEW_HISTORY_ID_LIMIT_EXCEEDED");
                counts.merge(identity, 1L, Long::sum);
                for (Party party : identities.getOrDefault(identity, List.of())) party.documentCount++;
            });
        }
        // Branch rows have role-specific tables; never attach a supplier branch by a customer's ID.
        for (String table : session.schemaColumns().keySet()) {
            String lower = table.toLowerCase(Locale.ROOT);
            if (!lower.contains("sucursal")) continue;
            String role = lower.startsWith("cliente") ? "cliente" : lower.startsWith("proveedor") ? "proveedor" : null;
            if (role == null) continue;
            session.forEachTable(table, null, row -> {
                String id = first(row.source(), role.equals("cliente") ? "ClienteID" : "ProveedorID", "EmpresaID");
                String address = address(row.source());
                if (!address.isBlank()) {
                    String identity = role + ":" + normalizedId(id);
                    if (!addresses.containsKey(identity)) require(addresses.size() < MAX_ROWS, "PARTY_REVIEW_ADDRESS_ID_LIMIT_EXCEEDED");
                    Set<String> book = addresses.computeIfAbsent(identity, ignored -> new LinkedHashSet<>());
                    require(book.size() < 500 || book.contains(address), "PARTY_REVIEW_ADDRESS_LIMIT_EXCEEDED");
                    book.add(address);
                    for (Party party : identities.getOrDefault(identity, List.of())) party.addresses.add(address);
                }
            });
        }
        EVIDENCE.put(session, new Evidence(session.sourceSha256(), counts, addresses));
    }

    private record Evidence(String sourceHash, Map<String, Long> counts, Map<String, Set<String>> addresses) {}

    private static String sharedCustomerCif(List<Party> group) {
        if (group.size() < 2 || !"cliente".equals(group.getFirst().role)) return null;
        String common = null;
        for (Party party : group) {
            String original = fiscalNumber(party.originalDocumentNumber);
            String effective = fiscalNumber(party.number);
            if (original.length() != 9 || !original.equals(effective)
                    || !validFiscal("cliente", "CIF", original)
                    || !(party.type == null || party.type.isBlank() || Set.of("NIF", "CIF").contains(party.type))
                    || (common != null && !common.equals(original))) return null;
            common = original;
        }
        return common;
    }

    private static String fiscalNumber(String value) { return value == null ? "" : value.trim().toUpperCase(Locale.ROOT); }

    public static boolean validFiscal(String table, String type, String number) {
        return ROLES.contains(table) && type != null && (!table.equals("proveedor") || !type.equals("DNI")) && validDocument(type, number);
    }

    /** Equivalent control algorithm to backend SpanishTaxId, kept independent of the operational runtime. */
    static boolean validDocument(String type, String number) {
        String value = key(number);
        if (!TYPES.contains(type) || value.isEmpty() || value.length() > 64 || value.codePoints().anyMatch(Character::isISOControl)) return false;
        if (Set.of("PASAPORTE", "OTRO").contains(type)) return value.codePoints().anyMatch(Character::isLetterOrDigit);
        if (type.equals("DNI") && !value.matches("[0-9]{8}[A-Z]")) return false;
        if (type.equals("NIE") && !value.matches("[XYZ][0-9]{7}[A-Z]")) return false;
        if (type.equals("CIF") && !value.matches("[ABCDEFGHJNPQRSUVW][0-9]{7}[0-9A-J]")) return false;
        String digits = null;
        if (value.matches("[0-9]{8}[A-Z]")) digits = value.substring(0, 8);
        else if (value.matches("[XYZ][0-9]{7}[A-Z]")) digits = "XYZ".indexOf(value.charAt(0)) + value.substring(1, 8);
        else if (value.matches("[KLM][0-9]{7}[A-Z]")) digits = "0" + value.substring(1, 8);
        if (digits != null) return value.charAt(8) == "TRWAGMYFPDXBNJZSQVHLCKE".charAt(Integer.parseInt(digits) % 23);
        if (!value.matches("[ABCDEFGHJNPQRSUVW][0-9]{7}[0-9A-J]")) return false;
        int sum = 0;
        for (int index = 1; index < 8; index++) {
            int digit = value.charAt(index) - '0';
            if (index % 2 == 1) { int doubled = digit * 2; sum += doubled / 10 + doubled % 10; }
            else sum += digit;
        }
        int control = (10 - sum % 10) % 10; char actual = value.charAt(8);
        return switch (value.charAt(0)) {
            case 'A', 'B', 'E', 'H' -> actual == Character.forDigit(control, 10);
            case 'P', 'Q', 'S' -> actual == "JABCDEFGHI".charAt(control);
            default -> actual == Character.forDigit(control, 10) || actual == "JABCDEFGHI".charAt(control);
        };
    }

    private static final class Party {
        final String role, rowId, sourceId, groupKey, originalLegalName, originalDocumentNumber;
        String legalName, type, number, owner;
        final Set<String> addresses = new LinkedHashSet<>();
        long documentCount;
        boolean effectiveCollision;
        Party(String role, DesktopMigrationTransform.Preview row) {
            this.role = role; rowId = row.sourceRowId(); owner = rowId;
            sourceId = normalizedId(row.source().get("EmpresaID"));
            originalLegalName = text(first(row.source(),"NombreES","NombreCN"));
            originalDocumentNumber = text(first(row.source(),"CIF","NumeroIVA"));
            String original = originalKey(originalDocumentNumber);
            groupKey = role + ":" + (original.isEmpty() ? "ROW:" + rowId : "DOC:" + original);
            legalName = first(row.result(), "targetName", "NombreES", "NombreCN");
            type = row.result().getOrDefault("targetDocumentType", "");
            number = row.result().containsKey("targetDocumentNumber") ? text(row.result().get("targetDocumentNumber")) : first(row.result(), "CIF", "NumeroIVA");
            String address = address(row.result()); if (!address.isBlank()) addresses.add(address);
        }
        boolean anchors(String documentType, String documentNumber) {
            String original = originalKey(originalDocumentNumber);
            return "cliente".equals(role) && Set.of("DNI", "NIF", "CIF", "NIE").contains(text(documentType))
                    && validFiscal(role, "NIF", original) && validFiscal(role, documentType, original)
                    && original.equals(originalKey(documentNumber));
        }
        List<String> reasons() {
            List<String> result = new ArrayList<>();
            if (type == null || type.isBlank()) result.add("DOCUMENT_TYPE_REQUIRED");
            else if (!TYPES.contains(type) || (role.equals("proveedor") && type.equals("DNI"))) result.add("DOCUMENT_TYPE_INVALID");
            if (key(number).isBlank()) result.add("DOCUMENT_NUMBER_REQUIRED");
            else if (type != null && !type.isBlank() && !validDocument(type, number)) result.add("DOCUMENT_NUMBER_INVALID");
            if (effectiveCollision) result.add("DUPLICATE_EFFECTIVE_DOCUMENT");
            return result;
        }
        Map<String, Object> view() {
            return Map.of("rowId", rowId, "sourceId", sourceId, "legalName", text(legalName),
                    "originalLegalName",originalLegalName,"originalDocumentNumber",originalDocumentNumber,
                    "documentType", text(type), "documentNumber", text(number),
                    "addresses", List.copyOf(addresses), "documentCount", documentCount);
        }
    }
    private static String address(Map<String, String> row) {
        return String.join(", ", List.of(first(row, "targetAddress", "Domicilio", "Direccion"),
                first(row, "targetPostalCode", "CodigoPostal"), first(row, "targetCity", "Poblacion"),
                first(row, "targetProvince", "Provincia"), first(row, "targetCountry", "CountryID", "Pais")).stream().filter(value -> !value.isBlank()).toList());
    }
    private static String first(Map<String, String> row, String... fields) {
        for (String field : fields) if (row.get(field) != null && !row.get(field).isBlank()) return row.get(field).strip();
        return "";
    }
    private static String text(String value) { return value == null ? "" : value.strip(); }
    private static String normalizedId(String value) { return LegacyOpeningDebtPlan.normalize(value); }
    private static String key(String value) { return DesktopMigrationSession.customerDocumentKey(value); }
    private static String originalKey(String value) { return key(value).replace(".", "").replace("/", ""); }
    private static String role(String row) { return row.substring(0, row.indexOf(':')); }
    private static long ordinal(String row) { return Long.parseLong(row.substring(row.indexOf(':') + 1)); }
    private static String string(JsonNode node, String field, int max) {
        JsonNode value = node.path(field);
        require(value.isTextual() && !value.asText().isBlank() && value.asText().length() <= max
                && value.asText().codePoints().noneMatch(Character::isISOControl), "PLAN_PARTY_REVIEW_VALUE_INVALID");
        return value.asText();
    }
    private static void require(boolean condition, String code) { DesktopMigrationTransform.require(condition, code); }
}
