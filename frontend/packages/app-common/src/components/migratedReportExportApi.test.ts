import { describe, expect, it, vi } from "vitest";
import { apiRequest } from "../api/client";
import { exportMigratedReport, migratedReportExportPath } from "./migratedReportExportApi";

vi.mock("../api/client", () => ({ apiRequest: vi.fn() }));

describe("migrated report export API", () => {
  it("sends the category and locale, omitting unused filters", async () => {
    const blob = new Blob(["xlsx"]);
    vi.mocked(apiRequest).mockResolvedValue(blob);
    const filters = { dateFrom: "2020-01-01", dateTo: "2020-12-31", query: "  factura  ", product: " " };
    const signal = new AbortController().signal;
    expect(await exportMigratedReport("COMPRA", "zh", filters, "token", signal)).toBe(blob);
    const [path, options] = vi.mocked(apiRequest).mock.calls.at(-1)!;
    const url = new URL(path, "http://localhost");
    expect(url.pathname).toBe("/migration-history/documents/export");
    expect(Object.fromEntries(url.searchParams)).toEqual({ category: "COMPRA", locale: "zh", dateFrom: "2020-01-01", dateTo: "2020-12-31", query: "factura" });
    expect(options).toEqual({ token: "token", signal, responseType: "blob" });
    expect(migratedReportExportPath("VENTA", "es", { dateFrom: "", dateTo: "", query: "", product: "" }))
      .toContain("category=VENTA&locale=es");
  });
});
