// @vitest-environment jsdom
import { describe, expect, it, vi } from "vitest";
import type { apiRequest } from "@tpverp/app-common";
import {
  exportMigrationHistoryExcel,
  loadMigrationHistoryDetail,
  loadMigrationHistoryDocuments,
  loadMigrationHistoryTotals,
  migrationHistoryQuery,
  saveMigrationHistoryExcel,
  type MigrationHistoryFilters,
  type MigrationHistoryPage,
} from "./migrationHistoryApi";

const filters: MigrationHistoryFilters = {
  category: "VENTA",
  dateFrom: "2025-01-01",
  dateTo: "2025-12-31",
  query: "  C-104  ",
  product: "  café  ",
};

const emptyPage: MigrationHistoryPage = {
  items: [],
  page: 2,
  size: 50,
  totalElements: 0,
  totalPages: 0,
};

describe("migration history API", () => {
  it("builds the list query with normalized filters and paging", async () => {
    const request = vi.fn().mockResolvedValue(emptyPage);

    await loadMigrationHistoryDocuments(filters, 2, "token", request as unknown as typeof apiRequest);

    expect(request).toHaveBeenCalledWith(
      "/migration-history/documents?category=VENTA&dateFrom=2025-01-01&dateTo=2025-12-31&query=C-104&product=caf%C3%A9&page=2&size=50",
      { token: "token" },
    );
  });

  it("encodes the selected document identifier", async () => {
    const request = vi.fn().mockResolvedValue({ document: {}, lines: [] });

    await loadMigrationHistoryDetail("document/1", "token", request as unknown as typeof apiRequest);

    expect(request).toHaveBeenCalledWith(
      "/migration-history/documents/document%2F1",
      { token: "token" },
    );
  });

  it("requests the exact filtered sales total without page limits", async () => {
    const request = vi.fn().mockResolvedValue({ documents: 3, countedDocuments: 2, total: "1234.5600" });
    await loadMigrationHistoryTotals(filters, "token", request as unknown as typeof apiRequest);
    expect(request).toHaveBeenCalledWith(
      "/migration-history/totals?category=VENTA&dateFrom=2025-01-01&dateTo=2025-12-31&query=C-104&product=caf%C3%A9",
      { token: "token" },
    );
  });

  it("requests the Excel export with the active filters, locale and authorization", async () => {
    const fetcher = vi.fn().mockResolvedValue(new Response(new Uint8Array([1, 2, 3]), { status: 200 }));

    const bytes = await exportMigrationHistoryExcel(filters, "es", "token", fetcher as unknown as typeof fetch);

    const [url, options] = fetcher.mock.calls[0] as [string, RequestInit];
    expect(url).toContain("/migration-history/documents/export?");
    expect(url).toContain(migrationHistoryQuery(filters, undefined, "es"));
    expect(options.headers).toEqual({ Authorization: "Bearer token" });
    expect([...bytes]).toEqual([1, 2, 3]);
  });

  it("uses the generic file name and reports a cancelled desktop save without failing", async () => {
    const previousDesktop = window.tpvDesktop;
    const saveFile = vi.fn().mockResolvedValue({ ok: true, canceled: true });
    Object.defineProperty(window, "tpvDesktop", {
      configurable: true,
      writable: true,
      value: { reports: { saveFile } },
    });

    try {
      await expect(saveMigrationHistoryExcel(new Uint8Array([1]))).resolves.toBe(false);
      expect(saveFile).toHaveBeenCalledWith(expect.objectContaining({
        defaultFileName: "migracion-datos.xlsx",
      }));
    } finally {
      Object.defineProperty(window, "tpvDesktop", {
        configurable: true,
        writable: true,
        value: previousDesktop,
      });
    }
  });
});
