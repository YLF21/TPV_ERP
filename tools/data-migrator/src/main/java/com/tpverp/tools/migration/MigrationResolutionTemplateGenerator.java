package com.tpverp.tools.migration;

import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Extracts only conflicts that require a technician decision. */
public final class MigrationResolutionTemplateGenerator {

    private boolean includeMissing;
    public MigrationResolutionTemplateGenerator() {}
    static MigrationResolutionTemplateGenerator legacyInventory() {
        var result = new MigrationResolutionTemplateGenerator(); result.includeMissing = true; return result;
    }
    /** Kept for callers using the old inventory constructor; voucher decisions no longer exist. */
    public MigrationResolutionTemplateGenerator(boolean ignoredIncludeInactiveVouchers) {}
    static MigrationResolutionTemplateGenerator desktop() { return new MigrationResolutionTemplateGenerator(); }

    private static final Set<String> TABLES = Set.of(
            "cliente", "proveedor", "articulo");

    public MigrationResolutionTemplate generate(Path source, String sourceSha256) {
        return generate(sourceSha256, consumer -> new LegacyArchiveTableReader().read(source, TABLES, consumer));
    }

    MigrationResolutionTemplate generateIncludingMissing(Path source, String sourceSha256) {
        return generateIncludingMissing(sourceSha256, consumer -> new LegacyArchiveTableReader().read(source, TABLES, consumer));
    }

    MigrationResolutionTemplate generateIncludingMissing(String sourceSha256,
            java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        return legacyInventory().generate(sourceSha256, rows);
    }

    MigrationResolutionTemplate generate(String sourceSha256,
            java.util.function.Consumer<java.util.function.Consumer<LegacyBackupRow>> rows) {
        String sourceHash = normalizedHash(sourceSha256);
        var inventory = new Inventory(sourceHash, includeMissing);
        rows.accept(row -> { if (TABLES.contains(row.table())) inventory.accept(row); });
        return inventory.template();
    }

    private static final class Inventory {

        private final String sourceHash;
        private final boolean includeMissing;
        private final List<PartyDraft> customers = new ArrayList<>();
        private final List<PartyDraft> suppliers = new ArrayList<>();
        private final List<ProductDraft> products = new ArrayList<>();

        private Inventory(String sourceHash, boolean includeMissing) {
            this.includeMissing = includeMissing;
            this.sourceHash = sourceHash;
        }

        private void accept(LegacyBackupRow row) {
            switch (row.table()) {
                case "cliente" -> customers.add(party(
                        LegacyMasterRowMappers.customer(row),
                        MigrationResolutionTemplate.PartyKind.CUSTOMER, includeMissing));
                case "proveedor" -> suppliers.add(party(
                        LegacyMasterRowMappers.supplier(row),
                        MigrationResolutionTemplate.PartyKind.SUPPLIER, includeMissing));
                case "articulo" -> products.add(product(LegacyMasterRowMappers.product(row)));
                default -> throw new IllegalArgumentException("RESOLUTION_ENTITY_INVALID");
            }
        }

        private MigrationResolutionTemplate template() {
            List<MigrationResolutionTemplate.PartyConflict> partyConflicts = new ArrayList<>();
            partyConflicts.addAll(partyConflicts(customers));
            partyConflicts.addAll(partyConflicts(suppliers));
            partyConflicts.sort(Comparator
                    .comparing(MigrationResolutionTemplate.PartyConflict::kind)
                    .thenComparing(MigrationResolutionTemplate.PartyConflict::sourceId));
            return new MigrationResolutionTemplate(
                    MigrationResolutionTemplate.FORMAT,
                    sourceHash,
                    Instant.now().toString(),
                    true,
                    partyConflicts,
                    productConflicts(),
                    voucherConflicts());
        }

        private List<MigrationResolutionTemplate.PartyConflict> partyConflicts(
                List<PartyDraft> sourceParties) {
            Map<String, Long> occurrences = new LinkedHashMap<>();
            sourceParties.stream()
                    .map(PartyDraft::currentDocumentNumber)
                    .filter(value -> value != null)
                    .map(MigrationResolutionTemplateGenerator::key)
                    .forEach(value -> occurrences.merge(value, 1L, Long::sum));
            return sourceParties.stream()
                    .filter(party -> party.currentDocumentNumber() == null ? includeMissing
                            : occurrences.get(key(party.currentDocumentNumber())) > 1)
                    .map(party -> new MigrationResolutionTemplate.PartyConflict(
                            token(sourceHash, "PARTY", party.kind().name(), party.sourceId(),
                                    nullable(party.currentDocumentNumber())),
                            party.kind(),
                            party.sourceId(),
                            party.displayName(),
                            party.currentDocumentNumber(),
                            null,
                            null))
                    .toList();
        }

        private List<MigrationResolutionTemplate.ProductIdentifierConflict> productConflicts() {
            Map<String, List<ProductDraft>> grouped = new LinkedHashMap<>();
            products.stream()
                    .filter(product -> product.barcode() != null)
                    .filter(product -> !key(product.barcode()).equals(key(product.sourceId())))
                    .forEach(product -> grouped
                            .computeIfAbsent(key(product.barcode()), ignored -> new ArrayList<>())
                            .add(product));
            return grouped.values().stream()
                    .filter(candidates -> candidates.stream()
                            .map(ProductDraft::sourceId)
                            .map(MigrationResolutionTemplateGenerator::key)
                            .distinct()
                            .count() > 1)
                    .map(candidates -> {
                        List<ProductDraft> sorted = candidates.stream()
                                .sorted(Comparator.comparing(ProductDraft::sourceId))
                                .toList();
                        ProductDraft first = sorted.getFirst();
                        List<MigrationResolutionTemplate.ProductCandidate> rendered = sorted.stream()
                                .map(candidate -> new MigrationResolutionTemplate.ProductCandidate(
                                        candidate.sourceId(), candidate.displayName()))
                                .toList();
                        return new MigrationResolutionTemplate.ProductIdentifierConflict(
                                token(sourceHash, "PRODUCT_IDENTIFIER", first.barcode(),
                                        sorted.stream().map(ProductDraft::sourceId).toArray(String[]::new)),
                                first.barcode(),
                                rendered,
                                null);
                    })
                    .sorted(Comparator.comparing(
                            MigrationResolutionTemplate.ProductIdentifierConflict::token))
                    .toList();
        }

        private List<MigrationResolutionTemplate.VoucherConflict> voucherConflicts() { return List.of(); }
    }

    private static PartyDraft party(
            LegacyCustomer party,
            MigrationResolutionTemplate.PartyKind kind, boolean legacy) {
        return new PartyDraft(
                kind,
                party.id(),
                displayName(party.spanishName(), party.chineseName(), party.id()),
                legacy ? party.fiscalIdentifier().or(() -> party.vatIdentifier()).orElse(null)
                        : DesktopPartyDocument.number(Map.of("CIF", party.fiscalIdentifier().orElse(""), "NumeroIVA", party.vatIdentifier().orElse(""))));
    }

    private static PartyDraft party(
            LegacySupplier party,
            MigrationResolutionTemplate.PartyKind kind, boolean legacy) {
        return new PartyDraft(
                kind,
                party.id(),
                displayName(party.spanishName(), party.chineseName(), party.id()),
                legacy ? party.fiscalIdentifier().or(() -> party.vatIdentifier()).orElse(null)
                        : DesktopPartyDocument.number(Map.of("CIF", party.fiscalIdentifier().orElse(""), "NumeroIVA", party.vatIdentifier().orElse(""))));
    }

    private static ProductDraft product(LegacyProduct product) {
        return new ProductDraft(
                product.id(),
                displayName(product.spanishName(), product.chineseName(), product.id()),
                product.barcode().orElse(null));
    }

    private static String displayName(
            Optional<String> spanish,
            Optional<String> chinese,
            String fallback) {
        return spanish.or(() -> chinese).orElse(fallback);
    }

    private static String normalizedHash(String sourceSha256) {
        String normalized = sourceSha256 == null ? "" : sourceSha256.strip().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[0-9A-F]{64}")) {
            throw new IllegalArgumentException("RESOLUTION_SOURCE_HASH_INVALID");
        }
        return normalized;
    }

    private static String key(String value) {
        return value.strip().toUpperCase(Locale.ROOT);
    }

    private static String nullable(String value) {
        return value == null ? "<NULL>" : value;
    }

    private static String token(String sourceHash, String... components) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, sourceHash);
            for (String component : components) {
                update(digest, component);
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("RESOLUTION_HASH_UNAVAILABLE", exception);
        }
    }

    private static String token(
            String sourceHash,
            String type,
            String value,
            String[] components) {
        var all = new ArrayList<String>();
        all.add(type);
        all.add(value);
        all.addAll(List.of(components));
        return token(sourceHash, all.toArray(String[]::new));
    }

    private static void update(MessageDigest digest, String value) {
        byte[] bytes = nullable(value).getBytes(StandardCharsets.UTF_8);
        digest.update(new byte[]{
                (byte) (bytes.length >>> 24),
                (byte) (bytes.length >>> 16),
                (byte) (bytes.length >>> 8),
                (byte) bytes.length});
        digest.update(bytes);
    }

    private record PartyDraft(
            MigrationResolutionTemplate.PartyKind kind,
            String sourceId,
            String displayName,
            String currentDocumentNumber) {
    }

    private record ProductDraft(String sourceId, String displayName, String barcode) {
    }

}
