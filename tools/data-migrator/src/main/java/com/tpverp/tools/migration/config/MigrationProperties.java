package com.tpverp.tools.migration.config;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("tpv.migration")
public class MigrationProperties {

    /** Desktop mode reads technician-owned environment only, never renderer credentials. */
    public static MigrationProperties fromEnvironment(java.util.Map<String, String> environment) {
        MigrationProperties properties = new MigrationProperties();
        properties.getDatabase().setUrl(environment.getOrDefault("TPV_DB_URL", ""));
        properties.getDatabase().setUsername(environment.getOrDefault("TPV_DB_USERNAME", ""));
        properties.getDatabase().setPassword(environment.getOrDefault("TPV_DB_PASSWORD", ""));
        properties.setPgDumpCommand(environment.getOrDefault("TPV_PG_DUMP_COMMAND", ""));
        properties.setPgRestoreCommand(environment.getOrDefault("TPV_PG_RESTORE_COMMAND", ""));
        properties.setResolutionSealKey(environment.getOrDefault("TPV_MIGRATION_RESOLUTION_KEY", ""));
        String directory = environment.get("TPV_MIGRATION_LOCK_DIRECTORY");
        if (directory != null && !directory.isBlank()) properties.setLockDirectory(Path.of(directory));
        return properties;
    }

    private int expectedSchemaVersion = 310;
    private Path lockDirectory = Path.of(System.getProperty("java.io.tmpdir"), "tpv-erp-migration");
    private String pgDumpCommand = "";
    private String pgRestoreCommand = "";
    private Duration pgCommandTimeout = Duration.ofMinutes(10);
    private String resolutionSealKey = "";
    private final Database database = new Database();

    public int getExpectedSchemaVersion() {
        return expectedSchemaVersion;
    }

    public void setExpectedSchemaVersion(int expectedSchemaVersion) {
        this.expectedSchemaVersion = expectedSchemaVersion;
    }

    public Path getLockDirectory() {
        return lockDirectory;
    }

    public void setLockDirectory(Path lockDirectory) {
        this.lockDirectory = lockDirectory;
    }

    public String getPgDumpCommand() {
        return pgDumpCommand;
    }

    public void setPgDumpCommand(String pgDumpCommand) {
        this.pgDumpCommand = pgDumpCommand;
    }

    public String getPgRestoreCommand() {
        return pgRestoreCommand;
    }

    public void setPgRestoreCommand(String pgRestoreCommand) {
        this.pgRestoreCommand = pgRestoreCommand;
    }

    public Duration getPgCommandTimeout() {
        return pgCommandTimeout;
    }

    public String getResolutionSealKey() {
        return resolutionSealKey;
    }

    public void setResolutionSealKey(String resolutionSealKey) {
        this.resolutionSealKey = resolutionSealKey;
    }

    public void setPgCommandTimeout(Duration pgCommandTimeout) {
        this.pgCommandTimeout = pgCommandTimeout;
    }

    public Database getDatabase() {
        return database;
    }

    public static final class Database {
        private String url = "";
        private String username = "";
        private String password = "";

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }
}
