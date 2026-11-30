package com.tpverp.tools.migration.resolution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

public final class MigrationResolutionFileReader {

    private static final long MAX_BYTES = 16L * 1024 * 1024;
    private final ObjectMapper mapper;

    public MigrationResolutionFileReader(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public MigrationResolutionTemplate readTemplate(Path source, Path input) {
        Path validated = validate(source, input);
        try {
            return mapper.readerFor(MigrationResolutionTemplate.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(validated.toFile());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("RESOLUTION_TEMPLATE_READ_FAILED", exception);
        }
    }

    private static Path validate(Path source, Path input) {
        if (source == null || input == null) {
            throw new IllegalArgumentException("RESOLUTION_INPUT_REQUIRED");
        }
        try {
            Path sourcePath = source.toAbsolutePath().normalize();
            Path candidate = input.toAbsolutePath().normalize();
            rejectIndirectPath(candidate);
            BasicFileAttributes attributes = Files.readAttributes(
                    candidate, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()
                    || attributes.isSymbolicLink()
                    || attributes.isOther()
                    || attributes.size() <= 0
                    || attributes.size() > MAX_BYTES
                    || Files.isSameFile(sourcePath, candidate)) {
                throw new IllegalArgumentException("RESOLUTION_INPUT_INVALID");
            }
            return candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new IllegalArgumentException("RESOLUTION_INPUT_INVALID", exception);
        }
    }

    private static void rejectIndirectPath(Path path) throws IOException {
        Path current = path.getRoot();
        for (Path part : path) {
            current = current == null ? part : current.resolve(part);
            BasicFileAttributes attributes = Files.readAttributes(
                    current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new IllegalArgumentException("RESOLUTION_INDIRECT_PATH_REJECTED");
            }
        }
    }
}
