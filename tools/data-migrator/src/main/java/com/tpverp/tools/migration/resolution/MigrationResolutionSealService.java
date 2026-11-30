package com.tpverp.tools.migration.resolution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.ObjectMapper;

public final class MigrationResolutionSealService {

    private static final String ALGORITHM = "HmacSHA256";
    private final ObjectMapper mapper;
    private final String configuredKey;

    public MigrationResolutionSealService(ObjectMapper mapper, String configuredKey) {
        this.mapper = mapper;
        this.configuredKey = configuredKey;
    }

    public SealedMigrationResolution seal(MigrationResolutionTemplate resolution) {
        String sealedAt = Instant.now().toString();
        String hmac = hmac(new Payload(
                SealedMigrationResolution.FORMAT,
                resolution.sourceSha256(),
                sealedAt,
                true,
                resolution));
        return new SealedMigrationResolution(
                SealedMigrationResolution.FORMAT,
                resolution.sourceSha256(),
                sealedAt,
                true,
                resolution,
                hmac);
    }

    public boolean verify(SealedMigrationResolution sealed) {
        String expected = hmac(new Payload(
                sealed.format(),
                sealed.sourceSha256(),
                sealed.sealedAt(),
                sealed.sensitive(),
                sealed.resolution()));
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                sealed.hmacSha256().getBytes(StandardCharsets.US_ASCII));
    }

    private String hmac(Payload payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key(), ALGORITHM));
            return HexFormat.of().withUpperCase().formatHex(
                    mac.doFinal(mapper.writeValueAsBytes(payload)));
        } catch (Exception exception) {
            throw new IllegalStateException("RESOLUTION_SEAL_FAILED", exception);
        }
    }

    private byte[] key() {
        if (configuredKey == null || configuredKey.isBlank()) {
            throw new IllegalStateException("RESOLUTION_SEAL_KEY_REQUIRED");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(configuredKey);
            if (decoded.length < 32) {
                throw new IllegalStateException("RESOLUTION_SEAL_KEY_TOO_SHORT");
            }
            return decoded;
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("RESOLUTION_SEAL_KEY_INVALID", exception);
        }
    }

    private record Payload(
            String format,
            String sourceSha256,
            String sealedAt,
            boolean sensitive,
            MigrationResolutionTemplate resolution) {
    }
}
