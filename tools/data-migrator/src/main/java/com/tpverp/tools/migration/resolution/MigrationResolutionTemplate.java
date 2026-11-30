package com.tpverp.tools.migration.resolution;

import java.util.List;

/** Sensitive technician-edited template bound to one exact source hash. */
public record MigrationResolutionTemplate(
        String format,
        String sourceSha256,
        String generatedAt,
        boolean sensitive,
        List<PartyConflict> parties,
        List<ProductIdentifierConflict> productIdentifiers,
        List<VoucherConflict> vouchers) {

    public static final String FORMAT = "MIGRACION_DATOS_RESOLUCION_V1";

    public MigrationResolutionTemplate {
        if (!FORMAT.equals(format)
                || sourceSha256 == null
                || !sourceSha256.matches("[0-9A-F]{64}")
                || generatedAt == null
                || generatedAt.isBlank()
                || !sensitive) {
            throw new IllegalArgumentException("RESOLUTION_TEMPLATE_HEADER_INVALID");
        }
        parties = List.copyOf(parties);
        productIdentifiers = List.copyOf(productIdentifiers);
        vouchers = List.copyOf(vouchers);
    }

    public record PartyConflict(
            String token,
            PartyKind kind,
            String sourceId,
            String displayName,
            String currentDocumentNumber,
            String resolvedDocumentType,
            String resolvedDocumentNumber) {
    }

    public enum PartyKind {
        CUSTOMER,
        SUPPLIER
    }

    public record ProductIdentifierConflict(
            String token,
            String identifier,
            List<ProductCandidate> candidates,
            String selectedOwnerSourceId) {

        public ProductIdentifierConflict {
            candidates = List.copyOf(candidates);
        }
    }

    public record ProductCandidate(String sourceId, String displayName) {
    }

    public record VoucherConflict(
            String token,
            String currentLocalizer,
            List<VoucherCandidate> candidates,
            String retainedSourceId) {

        public VoucherConflict {
            candidates = List.copyOf(candidates);
        }
    }

    public record VoucherCandidate(
            String sourceId,
            String amount,
            String date,
            String originType,
            String originId,
            String replacementLocalizer) {
    }
}
