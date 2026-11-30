import { describe, expect, it } from "vitest";
import { extractOperationErrorCode, migrationIssueHelp, operationErrorMessage } from "./i18n";

describe("migration mapping guidance", () => {
  it("explains blocked assignments and pending resolutions in all languages", () => {
    for (const locale of ["es", "en", "zh"] as const) {
      for (const code of ["STOCK_EFFECTIVE_KEY_COLLISION", "MAPPING_RESOLUTION_CONFLICT", "MAPPING_CONTACT_NAME_REQUIRED", "MAPPING_REFERENCE_UNRESOLVED", "MAPPING_VALUE_TOO_LONG", "RESOLUTION_VALUE_REQUIRED", "VOUCHER_DOCUMENT_NUMBER_INVALID", "VOUCHER_DOCUMENT_NUMBER_DUPLICATE", "VOUCHER_PRINT_CONFIGURED_TEMPLATE_MISSING"]) {
        expect(migrationIssueHelp(locale, code)).toBeTruthy();
        expect(operationErrorMessage(locale, code)).toBe(migrationIssueHelp(locale, code));
      }
      expect(migrationIssueHelp(locale, "SHARED_PRODUCT_BARCODE_OMITTED")).toBeTruthy();
    }
    expect(operationErrorMessage("es", "RESOLUTION_VALUE_REQUIRED")).toContain("Incidencias");
  });
});

describe("migration backup preparation diagnostics", () => {
  const codes = ["BACKUP_PREFLIGHT_REJECTED", "BACKUP_DIRECTORY_INVALID", "BACKUP_DATABASE_SIZE_INVALID",
    "BACKUP_FREE_SPACE_CHECK_FAILED", "BACKUP_SPACE_INSUFFICIENT", "BACKUP_PG_DUMP_EXECUTABLE_INVALID",
    "BACKUP_PG_RESTORE_EXECUTABLE_INVALID", "BACKUP_CONFIGURATION_INVALID", "BACKUP_CONNECTION_OPTIONS_INVALID",
    "BACKUP_SNAPSHOT_REQUIRED", "BACKUP_SERVER_VERSION_INVALID", "BACKUP_PG_DUMP_VERSION_CHECK_FAILED",
    "BACKUP_PG_RESTORE_VERSION_CHECK_FAILED", "BACKUP_PG_DUMP_DEPENDENCY_MISSING",
    "BACKUP_PG_RESTORE_DEPENDENCY_MISSING", "BACKUP_TOOL_VERSION_MISMATCH",
    "BACKUP_VOLUME_PUBLICATION_UNSUPPORTED", "BACKUP_DUMP_FAILED", "BACKUP_ARCHIVE_CATALOG_UNREADABLE",
    "BACKUP_PREPARATION_FAILED", "BACKUP_PUBLISHED_REQUIRES_INTERVENTION", "PREPARE_SOURCE_EXPECTATIONS_FAILED",
    "PREPARE_SNAPSHOT_EXPORT_FAILED", "PREPARATION_EXPIRED"];
  it("extracts safe backup and prepare codes from the IPC error", () => {
    for (const code of codes) expect(extractOperationErrorCode(`Error invoking remote method: ${code}`)).toBe(code);
    expect(extractOperationErrorCode("some untrusted detail")).toBe("MIGRATION_OPERATION_FAILED");
  });
  it("gives actionable localized guidance for every backup/preparation code", () => {
    for (const locale of ["es", "en", "zh"] as const) {
      for (const code of codes) {
        const help = migrationIssueHelp(locale, code);
        expect(help, `${locale}: ${code}`).toBeTruthy();
        expect(operationErrorMessage(locale, code)).toBe(help);
      }
      const dump = operationErrorMessage(locale, "BACKUP_PG_DUMP_DEPENDENCY_MISSING");
      const restore = operationErrorMessage(locale, "BACKUP_PG_RESTORE_DEPENDENCY_MISSING");
      expect(dump).toContain("pg_dump"); expect(restore).toContain("pg_restore");
      expect(dump).not.toBe(restore);
      expect(operationErrorMessage(locale, "BACKUP_PUBLISHED_REQUIRES_INTERVENTION"))
        .not.toBe(operationErrorMessage(locale, "BACKUP_PREPARATION_FAILED"));
    }
  });
});
