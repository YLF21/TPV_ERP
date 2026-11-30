package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DesktopMigrationStdioTest {
    @Test void reportsActionableBackupCodesThroughNormalPrepareChannelWithoutPrivateDetails() throws Exception {
        var mapper=JsonMapper.builder().build();
        for(String code:java.util.List.of("BACKUP_PG_DUMP_DEPENDENCY_MISSING","BACKUP_PG_RESTORE_DEPENDENCY_MISSING","BACKUP_DIRECTORY_INVALID")) {
            var output=new ByteArrayOutputStream();
            DesktopMigrationStdio.serve(new ByteArrayInputStream("{\"id\":\"1\",\"command\":\"PREPARE\",\"args\":{}}\n".getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(output,true,StandardCharsets.UTF_8),mapper,(command,args)-> {
                        throw new com.tpverp.tools.migration.backup.BackupException(code,"PRIVATE_PATH password=SECRET",new IllegalStateException("PRIVATE_CAUSE"));
                    });
            assertThat(mapper.readTree(output.toByteArray()).at("/error/code").asText()).isEqualTo(code);
            assertThat(output.toString(StandardCharsets.UTF_8)).doesNotContain("PRIVATE","SECRET","password");
        }
    }
    @Test void framesResponsesAndDoesNotExposeRawErrors() throws Exception {
        var mapper=JsonMapper.builder().build();
        var input=new ByteArrayInputStream(("{\"id\":\"1\",\"command\":\"TABLES\",\"args\":{}}\n"
                +"{\"id\":\"2\",\"command\":\"ROWS\",\"args\":{}}\n"
                +"{\"id\":\"3\",\"command\":\"EXECUTE_SQL\",\"args\":{}}\n")
                .getBytes(StandardCharsets.UTF_8));
        var bytes=new ByteArrayOutputStream();
        DesktopMigrationStdio.serve(input,new PrintStream(bytes,true,StandardCharsets.UTF_8),mapper,(command,args)-> {
            if(command.equals("ROWS")) throw new IllegalStateException("Private customer path and password 123");
            return Map.of("count",3);
        });
        var frames=bytes.toString(StandardCharsets.UTF_8).lines().map(mapper::readTree).toList();
        assertThat(frames).hasSize(3);
        assertThat(frames.get(0).path("result").path("count").asInt()).isEqualTo(3);
        assertThat(frames.get(1).path("error").path("code").asText()).isEqualTo("MIGRATION_REQUEST_FAILED");
        assertThat(frames.get(2).path("error").path("code").asText()).isEqualTo("REQUEST_INVALID");
        assertThat(bytes.toString(StandardCharsets.UTF_8)).doesNotContain("Private","password");
    }

    @Test void requiresIdsAndObjectArguments() throws Exception {
        var mapper=JsonMapper.builder().build(); var output=new ByteArrayOutputStream();
        DesktopMigrationStdio.serve(new ByteArrayInputStream("{\"command\":\"IMPORT\",\"args\":[]}\n".getBytes(StandardCharsets.UTF_8)),
                new PrintStream(output),mapper,(command,args)->{throw new AssertionError("must not dispatch");});
        assertThat(mapper.readTree(output.toByteArray()).path("ok").asBoolean()).isFalse();
    }

    @Test void writesUtf8FramesEvenWhenPrintStreamUsesWindows1252() throws Exception {
        var mapper = JsonMapper.builder().build();
        var bytes = new ByteArrayOutputStream();
        String legalName = "José 北京";
        DesktopMigrationStdio.serve(
                new ByteArrayInputStream("{\"id\":\"1\",\"command\":\"PARTY_REVIEW\",\"args\":{}}\n"
                        .getBytes(StandardCharsets.UTF_8)),
                new PrintStream(bytes, true, Charset.forName("windows-1252")), mapper,
                (command, args) -> Map.of("legalName", legalName));

        String expected = "{\"id\":\"1\",\"ok\":true,\"result\":{\"legalName\":\"" + legalName + "\"}}\n";
        assertThat(bytes.toByteArray()).isEqualTo(expected.getBytes(StandardCharsets.UTF_8));
        assertThat(mapper.readTree(bytes.toByteArray()).at("/result/legalName").asText()).isEqualTo(legalName);
    }
}
