package com.tpverp.tools.migration.resolution;

/** HMAC-protected technician decisions. The payload remains sensitive. */
public record SealedMigrationResolution(
        String format,
        String sourceSha256,
        String sealedAt,
        boolean sensitive,
        MigrationResolutionTemplate resolution,
        String hmacSha256) {

    public static final String FORMAT = "MIGRACION_DATOS_RESOLUCION_SELLADA_V1";

    public SealedMigrationResolution {
        if (!FORMAT.equals(format)
                || sourceSha256 == null
                || !sourceSha256.matches("[0-9A-F]{64}")
                || sealedAt == null
                || sealedAt.isBlank()
                || !sensitive
                || resolution == null
                || !sourceSha256.equals(resolution.sourceSha256())
                || hmacSha256 == null
                || !hmacSha256.matches("[0-9A-F]{64}")) {
            throw new IllegalArgumentException("SEALED_RESOLUTION_INVALID");
        }
    }
}
