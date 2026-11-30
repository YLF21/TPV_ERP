package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrphanBootstrapSessionCliTest {
    static String[] arguments(String... suffix) {
        String id = "11111111-1111-1111-1111-111111111111";
        var args = new ArrayList<>(List.of("cerrar-sesiones-alta", "--empresa", id, "--tienda", id,
                "--empresa-saas", id, "--tienda-saas", id, "--sesiones", id,
                "--actor", "technician-42", "--motivo", "Expired onboarding sessions; approved ticket INC-42"));
        args.addAll(List.of(suffix));
        return args.toArray(String[]::new);
    }

    @Test void requiresExplicitModeAndConfirmationOnlyForApply() {
        assertFalse(OrphanBootstrapSessionRequest.parse(arguments("--dry-run")).apply());
        assertTrue(OrphanBootstrapSessionRequest.parse(arguments("--aplicar", "--confirmar", "a".repeat(64))).apply());
        for (String[] invalid : List.of(arguments(), arguments("--aplicar"),
                arguments("--dry-run", "--aplicar"), arguments("--dry-run", "--confirmar", "a".repeat(64)),
                arguments("--aplicar", "--confirmar", "yes"), arguments("--dry-run", "--dry-run"),
                arguments("--dry-run", "--timeout", "0"), arguments("--dry-run", "--sql", "delete from sesion")))
            assertThrows(IllegalArgumentException.class, () -> OrphanBootstrapSessionRequest.parse(invalid));
    }

    @Test void refusesMissingIdentityInvalidIdsDuplicatesAndControlCharacters() {
        for (int position : List.of(2, 4, 6, 8, 10, 12, 14)) {
            String[] missing = arguments("--dry-run"); missing[position] = " ";
            assertThrows(IllegalArgumentException.class, () -> OrphanBootstrapSessionRequest.parse(missing));
        }
        for (String raw : List.of("1-1-1-1-1", "ADMIN", new UUID(0, 0).toString(),
                "11111111-1111-1111-1111-111111111111,11111111-1111-1111-1111-111111111111")) {
            String[] invalid = arguments("--dry-run"); invalid[10] = raw;
            assertThrows(IllegalArgumentException.class, () -> OrphanBootstrapSessionRequest.parse(invalid));
        }
        String[] controls = arguments("--dry-run"); controls[14] = "reason\nfake log";
        assertThrows(IllegalArgumentException.class, () -> OrphanBootstrapSessionRequest.parse(controls));
    }

    @Test void acceptsOnlySimpleExplicitLoopbackDatabaseUrls() {
        for (String host : List.of("localhost", "127.0.0.1", "[::1]"))
            assertDoesNotThrow(() -> OrphanBootstrapSessionCli.requireLocalUrl("jdbc:postgresql://" + host + ":5432/test_db"));
        for (String invalid : List.of("jdbc:postgresql://192.168.0.1/db", "jdbc:postgresql:db",
                "jdbc:h2:mem:db", "jdbc:postgresql://localhost/db?password=secret",
                "jdbc:postgresql://localhost.evil/db", "jdbc:postgresql://user:pass@localhost/db"))
            assertThrows(IllegalStateException.class, () -> OrphanBootstrapSessionCli.requireLocalUrl(invalid));
    }

    @Test void configurationFailuresDoNotPrintCredentialsOrUntrustedInput() {
        var output = new ByteArrayOutputStream(); var error = new ByteArrayOutputStream();
        int status = OrphanBootstrapSessionCli.run(arguments("--dry-run"),
                Map.of("TPV_DB_URL", "jdbc:postgresql://remote/db?password=DO_NOT_PRINT"),
                new PrintStream(output), new PrintStream(error));
        assertEquals(1, status);
        assertTrue(error.toString().contains("BOOTSTRAP_SESSION_LOCAL_DATABASE_REQUIRED"));
        assertFalse(error.toString().contains("DO_NOT_PRINT")); assertEquals("", output.toString());
    }

    @Test void digestCanonicalizesMapOrdering() {
        var first = new java.util.LinkedHashMap<String, Object>(); first.put("b", 2); first.put("a", Map.of("y", 2, "x", 1));
        var second = new java.util.LinkedHashMap<String, Object>(); second.put("a", Map.of("x", 1, "y", 2)); second.put("b", 2);
        assertEquals(OrphanBootstrapSessionCloser.digest(first), OrphanBootstrapSessionCloser.digest(second));
        second.put("b", 3);
        assertNotEquals(OrphanBootstrapSessionCloser.digest(first), OrphanBootstrapSessionCloser.digest(second));
    }

    @Test void failedRollbackNeverEnablesAutocommitOnUnknownTransaction() throws Exception {
        var connection = org.mockito.Mockito.mock(java.sql.Connection.class);
        org.mockito.Mockito.when(connection.getAutoCommit()).thenReturn(true);
        org.mockito.Mockito.when(connection.createStatement()).thenThrow(new java.sql.SQLException("initial failure"));
        org.mockito.Mockito.doThrow(new java.sql.SQLException("rollback failure")).when(connection).rollback();
        var failure = assertThrows(java.sql.SQLException.class, () -> new OrphanBootstrapSessionCloser().execute(
                connection, OrphanBootstrapSessionRequest.parse(arguments("--dry-run")), "test-os-user"));
        assertEquals(1, failure.getSuppressed().length);
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.never()).setAutoCommit(true);
        org.mockito.Mockito.verify(connection).setAutoCommit(false);
    }

    @Test void timeoutRemainsPinnedToOfficialBackendAndCliIsAbsentFromDesktopGateway() throws Exception {
        Path backend = Path.of("../../backend/src/main/java/com/tpverp/backend/security/api");
        assertTrue(Files.readString(backend.resolve("SecurityConfiguration.java")).contains("Duration.ofHours(12), terminalRepository"));
        assertTrue(Files.readString(backend.resolve("BearerSessionFilter.java")).contains("!session.isExpired(now, maximumLifetime)"));
        assertEquals(12, OrphanBootstrapSessionCloser.IDLE_TIMEOUT.toHours());
        for (String filename : List.of("DesktopMigrationGateway.java", "DesktopMigrationStdio.java", "DesktopMigrationSession.java")) {
            String source = Files.readString(Path.of("src/main/java/com/tpverp/tools/migration", filename));
            assertFalse(source.contains("OrphanBootstrapSession"));
            assertFalse(source.contains("cerrar-sesiones-alta"));
        }
        try (var gateway = new DesktopMigrationGateway(tools.jackson.databind.json.JsonMapper.builder().build(),
                new com.tpverp.tools.migration.config.MigrationProperties())) {
            assertThrows(IllegalArgumentException.class, () -> gateway.dispatch("cerrar-sesiones-alta",
                    tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()));
        }
    }
}
