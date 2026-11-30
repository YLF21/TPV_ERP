package com.tpverp.tools.migration.cli;

enum MigrationExitCode {
    SUCCESS(0),
    ERROR(1),
    USAGE(2),
    SOURCE_BLOCKED(3),
    PREFLIGHT_REJECTED(4),
    LOCK_UNAVAILABLE(5),
    BACKUP_FAILED(6),
    RESOLUTION_INVALID(8),
    POST_BACKUP_FAILURE(11);

    private final int value;

    MigrationExitCode(int value) {
        this.value = value;
    }

    int value() {
        return value;
    }
}
