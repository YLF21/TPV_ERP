package com.tpverp.tools.migration.backup;

import com.tpverp.tools.migration.preflight.PreflightReport;

public record BackupManifest(
        int manifestVersion,
        String operationLabel,
        String backupToken,
        String createdAt,
        String format,
        int serverMajorVersion,
        int pgDumpMajorVersion,
        int pgRestoreMajorVersion,
        long databaseBytes,
        long requiredFreeBytes,
        long backupBytes,
        String backupSha256,
        String archiveValidation,
        boolean automaticRestorePerformed,
        PreflightReport preflight) {
}
