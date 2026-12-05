package com.tpverp.tools.migration;

import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Rebuilds the conflict inventory and accepts only complete explicit decisions. */
public final class MigrationResolutionValidator {

    private static final Set<String> DOCUMENT_TYPES = Set.of(
            "DNI", "NIF", "CIF", "NIE", "PASAPORTE", "OTRO");
    private static final Set<String> RESERVED_TABLES = Set.of(
            "cliente", "proveedor");

    private final MigrationResolutionTemplateGenerator generator;

    public MigrationResolutionValidator(MigrationResolutionTemplateGenerator generator) {
        this.generator = generator;
    }

    public MigrationResolutionTemplate validate(
            Path source,
            String sourceSha256,
            MigrationResolutionTemplate supplied) {
        return validate(sourceSha256, supplied,
                generator.generateIncludingMissing(source, sourceSha256), reservedValues(source));
    }

    MigrationResolutionTemplate validate(String sourceSha256, MigrationResolutionTemplate supplied,
            java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        var inventory = new ReservedInventory();
        rows.accept(row -> { if (RESERVED_TABLES.contains(row.table())) inventory.accept(row); });
        return validate(sourceSha256, supplied, generator.generateIncludingMissing(sourceSha256, rows), inventory.result());
    }

    private MigrationResolutionTemplate validate(String sourceSha256,
            MigrationResolutionTemplate supplied, MigrationResolutionTemplate expected, ReservedValues reserved) {
        if (supplied == null || !sourceSha256.equals(supplied.sourceSha256())) {
            throw invalid("RESOLUTION_SOURCE_MISMATCH");
        }
        List<MigrationResolutionTemplate.PartyConflict> parties = validateParties(
                expected.parties().stream().filter(party -> DesktopPartyDocument.nullable(party.currentDocumentNumber()) != null
                        || supplied.parties().stream().anyMatch(value -> value.token().equals(party.token()))).toList(), supplied.parties(), reserved);
        List<MigrationResolutionTemplate.ProductIdentifierConflict> products = validateProducts(
                expected.productIdentifiers(), supplied.productIdentifiers());
        List<MigrationResolutionTemplate.VoucherConflict> vouchers = validateDesktopVouchers(expected.vouchers(), supplied.vouchers());
        return new MigrationResolutionTemplate(
                MigrationResolutionTemplate.FORMAT,
                sourceSha256,
                supplied.generatedAt(),
                true,
                parties,
                products,
                vouchers);
    }

    private static List<MigrationResolutionTemplate.VoucherConflict> validateDesktopVouchers(
            List<MigrationResolutionTemplate.VoucherConflict> expected, List<MigrationResolutionTemplate.VoucherConflict> supplied) {
        for (var group : supplied) {
            if (group.retainedSourceId() != null && !group.retainedSourceId().isBlank()
                    || group.candidates().stream().anyMatch(candidate -> candidate.replacementLocalizer() != null && !candidate.replacementLocalizer().isBlank()))
                throw invalid("RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
        }
        var suppliedByToken = uniqueByToken(supplied, MigrationResolutionTemplate.VoucherConflict::token);
        if (suppliedByToken.size() != expected.size()) throw invalid("RESOLUTION_VOUCHER_SET_MISMATCH");
        for (var group : expected) {
            var proposal = suppliedByToken.get(group.token());
            if (proposal == null || !group.currentLocalizer().equals(proposal.currentLocalizer())
                    || !sameVoucherCandidates(group.candidates(), proposal.candidates())) throw invalid("RESOLUTION_VOUCHER_TAMPERED");
        }
        return expected;
    }

    private static List<MigrationResolutionTemplate.PartyConflict> validateParties(
            List<MigrationResolutionTemplate.PartyConflict> expected,
            List<MigrationResolutionTemplate.PartyConflict> supplied,
            ReservedValues reserved) {
        Map<String, MigrationResolutionTemplate.PartyConflict> suppliedByToken = uniqueByToken(
                supplied, MigrationResolutionTemplate.PartyConflict::token);
        if (suppliedByToken.size() != expected.size()) {
            throw invalid("RESOLUTION_PARTY_SET_MISMATCH");
        }
        Set<String> customerDocuments = new HashSet<>(reserved.customerDocuments());
        Set<String> supplierDocuments = new HashSet<>(reserved.supplierDocuments());
        var result = new ArrayList<MigrationResolutionTemplate.PartyConflict>();
        for (var expectedItem : expected) {
            var suppliedItem = suppliedByToken.get(expectedItem.token());
            if (suppliedItem == null || !samePartySource(expectedItem, suppliedItem)) {
                throw invalid("RESOLUTION_PARTY_TAMPERED");
            }
            String type = normalizedRequired(suppliedItem.resolvedDocumentType(), 16);
            String number = normalizedRequired(suppliedItem.resolvedDocumentNumber(), 64);
            if (!DOCUMENT_TYPES.contains(type) || ("DNI".equals(type)
                    && expectedItem.kind() == MigrationResolutionTemplate.PartyKind.SUPPLIER)) {
                throw invalid("RESOLUTION_DOCUMENT_TYPE_INVALID");
            }
            Set<String> documents = expectedItem.kind()
                    == MigrationResolutionTemplate.PartyKind.CUSTOMER
                    ? customerDocuments : supplierDocuments;
            if (!documents.add(number)) {
                throw invalid("RESOLUTION_DOCUMENT_NOT_UNIQUE");
            }
            result.add(new MigrationResolutionTemplate.PartyConflict(
                    expectedItem.token(), expectedItem.kind(), expectedItem.sourceId(),
                    expectedItem.displayName(), expectedItem.currentDocumentNumber(), type, number));
        }
        return result.stream()
                .sorted(Comparator.comparing(MigrationResolutionTemplate.PartyConflict::token))
                .toList();
    }

    private static List<MigrationResolutionTemplate.ProductIdentifierConflict> validateProducts(
            List<MigrationResolutionTemplate.ProductIdentifierConflict> expected,
            List<MigrationResolutionTemplate.ProductIdentifierConflict> supplied) {
        Map<String, MigrationResolutionTemplate.ProductIdentifierConflict> suppliedByToken =
                uniqueByToken(supplied, MigrationResolutionTemplate.ProductIdentifierConflict::token);
        if (suppliedByToken.size() != expected.size()) {
            throw invalid("RESOLUTION_PRODUCT_SET_MISMATCH");
        }
        var result = new ArrayList<MigrationResolutionTemplate.ProductIdentifierConflict>();
        for (var expectedItem : expected) {
            var suppliedItem = suppliedByToken.get(expectedItem.token());
            if (suppliedItem == null
                    || !expectedItem.identifier().equals(suppliedItem.identifier())
                    || !expectedItem.candidates().equals(suppliedItem.candidates())) {
                throw invalid("RESOLUTION_PRODUCT_TAMPERED");
            }
            // Product conflicts are an inventory, never permission to discard another product's barcode.
            if (suppliedItem.selectedOwnerSourceId() != null && !suppliedItem.selectedOwnerSourceId().isBlank()) {
                throw invalid("RESOLUTION_PRODUCT_OWNER_UNSUPPORTED");
            }
            result.add(new MigrationResolutionTemplate.ProductIdentifierConflict(
                    expectedItem.token(), expectedItem.identifier(), expectedItem.candidates(),
                    null));
        }
        return result.stream()
                .sorted(Comparator.comparing(
                        MigrationResolutionTemplate.ProductIdentifierConflict::token))
                .toList();
    }

    private static ReservedValues reservedValues(Path source) {
        var inventory = new ReservedInventory();
        new LegacyArchiveTableReader().read(source, RESERVED_TABLES, inventory::accept);
        return inventory.result();
    }

    private static final class ReservedInventory {

        private final Map<String, Long> customerDocuments = new HashMap<>();
        private final Map<String, Long> supplierDocuments = new HashMap<>();

        private void accept(LegacyBackupRow row) {
            switch (row.table()) {
                case "cliente" -> {
                    var customer = LegacyMasterRowMappers.customer(row);
                    addParty(customer.fiscalIdentifier()
                            .or(customer::vatIdentifier)
                            .orElse(null), customerDocuments);
                }
                case "proveedor" -> {
                    var supplier = LegacyMasterRowMappers.supplier(row);
                    addParty(supplier.fiscalIdentifier()
                            .or(supplier::vatIdentifier)
                            .orElse(null), supplierDocuments);
                }
                default -> throw invalid("RESOLUTION_RESERVED_ENTITY_INVALID");
            }
        }

        private ReservedValues result() {
            return new ReservedValues(
                    uniqueValues(customerDocuments),
                    uniqueValues(supplierDocuments));
        }

        private static void addParty(String value, Map<String, Long> target) {
            if (value != null && !value.isBlank()) {
                target.merge(key(value), 1L, Long::sum);
            }
        }

        private static Set<String> uniqueValues(Map<String, Long> occurrences) {
            var values = new HashSet<String>();
            occurrences.forEach((value, count) -> {
                if (count == 1) {
                    values.add(value);
                }
            });
            return values;
        }
    }

    private static boolean samePartySource(
            MigrationResolutionTemplate.PartyConflict expected,
            MigrationResolutionTemplate.PartyConflict supplied) {
        return expected.kind() == supplied.kind()
                && expected.sourceId().equals(supplied.sourceId())
                && expected.displayName().equals(supplied.displayName())
                && java.util.Objects.equals(
                        expected.currentDocumentNumber(), supplied.currentDocumentNumber());
    }

    private static boolean sameVoucherCandidates(
            List<MigrationResolutionTemplate.VoucherCandidate> expected,
            List<MigrationResolutionTemplate.VoucherCandidate> supplied) {
        if (expected.size() != supplied.size()) {
            return false;
        }
        Map<String, MigrationResolutionTemplate.VoucherCandidate> suppliedById = uniqueByToken(
                supplied, MigrationResolutionTemplate.VoucherCandidate::sourceId);
        return expected.stream().allMatch(candidate -> {
            var actual = suppliedById.get(candidate.sourceId());
            return actual != null
                    && candidate.sourceId().equals(actual.sourceId())
                    && candidate.amount().equals(actual.amount())
                    && java.util.Objects.equals(candidate.date(), actual.date())
                    && java.util.Objects.equals(candidate.originType(), actual.originType())
                    && java.util.Objects.equals(candidate.originId(), actual.originId());
        });
    }

    private static <T> Map<String, T> uniqueByToken(
            List<T> values,
            java.util.function.Function<T, String> token) {
        if (values == null) {
            throw invalid("RESOLUTION_LIST_REQUIRED");
        }
        var result = new LinkedHashMap<String, T>();
        for (T value : values) {
            String key = token.apply(value);
            if (key == null || result.put(key, value) != null) {
                throw invalid("RESOLUTION_DUPLICATE_TOKEN");
            }
        }
        return result;
    }

    private static String normalizedRequired(String value, int maxLength) {
        if (value == null) {
            throw invalid("RESOLUTION_VALUE_REQUIRED");
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw invalid("RESOLUTION_VALUE_INVALID");
        }
        return normalized;
    }

    private static String key(String value) {
        return value.strip().toUpperCase(Locale.ROOT);
    }

    private static IllegalArgumentException invalid(String code) {
        return new IllegalArgumentException(code);
    }

    private record ReservedValues(
            Set<String> customerDocuments,
            Set<String> supplierDocuments) {
    }
}
