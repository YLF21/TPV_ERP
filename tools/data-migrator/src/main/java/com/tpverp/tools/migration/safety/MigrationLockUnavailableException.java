package com.tpverp.tools.migration.safety;

public final class MigrationLockUnavailableException extends RuntimeException {

    public MigrationLockUnavailableException(String message) {
        super(message);
    }

    public MigrationLockUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
