package com.tpverp.tools.migration.backup;

public class BackupException extends RuntimeException {
    private final String code;

    public BackupException(String message) {
        this("BACKUP_PREPARATION_FAILED", message, null);
    }

    public BackupException(String message, Throwable cause) {
        this("BACKUP_PREPARATION_FAILED", message, cause);
    }

    public BackupException(String code, String message, Throwable cause) {
        super(message, cause);
        if (code == null || !code.matches("BACKUP_[A-Z0-9_]{1,72}")) throw new IllegalArgumentException("BACKUP_ERROR_CODE_INVALID");
        this.code = code;
    }

    /** Stable public diagnostic; the message/cause may contain private OS details. */
    public String code() { return code; }
}
