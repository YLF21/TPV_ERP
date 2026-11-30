package com.tpverp.tools.migration.backup;

public final class PostBackupFailureException extends BackupException {

    private final BackupManifest manifest;

    public PostBackupFailureException(BackupManifest manifest, Throwable cause) {
        super("BACKUP_PUBLISHED_REQUIRES_INTERVENTION", "El backup ya fue publicado y la preparación requiere intervención", cause);
        this.manifest = java.util.Objects.requireNonNull(manifest, "manifest");
    }

    public BackupManifest manifest() {
        return manifest;
    }
}
