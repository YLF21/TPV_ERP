package com.tpverp.tools.migration;

import com.tpverp.tools.migration.config.MigrationProperties;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Framed local IPC only. No TCP listener, credentials, raw exceptions or source paths in errors. */
public final class DesktopMigrationStdio {
    private static final int MAX_REQUEST_CHARS = 16 * 1024 * 1024;
    private static final Set<String> COMMANDS = Set.of("OPEN","TABLES","ROWS","RESOLUTIONS","PARTY_REVIEW","SIMULATE",
            "CHECK_TARGET","PREPARE","IMPORT","CANCEL","RECOVER_RECEIPT");
    private DesktopMigrationStdio() {}

    public static void run(InputStream input, PrintStream output, MigrationProperties properties) {
        ObjectMapper mapper = JsonMapper.builder().build();
        try (var gateway = new DesktopMigrationGateway(mapper,properties)) {
            serve(input,output,mapper,gateway::dispatch);
        } catch (Exception e) {
            // EOF and shutdown never print source details or a Spring startup trace.
        }
    }

    static void serve(InputStream input, PrintStream output, ObjectMapper mapper,
            BiFunction<String,JsonNode,Object> dispatcher) throws java.io.IOException {
        var reader = new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
        String line;
        while ((line=readFrame(reader)) != null) {
            Object id = null;
            Map<String,Object> response = new LinkedHashMap<>();
            try {
                JsonNode request = mapper.readTree(line);
                if (request == null || !request.isObject() || !request.path("id").isTextual()
                        || request.path("id").asText().length() > 100) throw new IllegalArgumentException("REQUEST_INVALID");
                id = request.path("id").asText();
                String command = request.path("command").asText();
                if (!COMMANDS.contains(command) || !request.path("args").isObject()) throw new IllegalArgumentException("REQUEST_INVALID");
                response.put("id",id); response.put("ok",true);
                response.put("result",dispatcher.apply(command,request.path("args")));
            } catch (Exception e) {
                response.clear(); response.put("id",id); response.put("ok",false);
                String code = e instanceof com.tpverp.tools.migration.backup.BackupException backup ? backup.code() : e.getMessage();
                if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,79}")) code = "MIGRATION_REQUEST_FAILED";
                response.put("error",Map.of("code",code));
            }
            byte[] frame = (mapper.writeValueAsString(response) + "\n").getBytes(StandardCharsets.UTF_8);
            output.write(frame); output.flush();
            if (output.checkError()) return;
        }
    }

    private static String readFrame(BufferedReader reader) throws java.io.IOException {
        var line = new StringBuilder(); int character;
        while ((character=reader.read()) != -1) {
            if (character == '\n') return line.toString();
            if (line.length() >= MAX_REQUEST_CHARS) throw new java.io.IOException("REQUEST_TOO_LARGE");
            if (character != '\r') line.append((char)character);
        }
        return line.isEmpty() ? null : line.toString();
    }
}
