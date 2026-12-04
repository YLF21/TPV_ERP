import { apiRequest } from "../api/client";
import type { LocaleCode } from "../types";

export type MigratedReportCategory = "VENTA" | "COMPRA";
export type MigratedReportExportFilters = {
  dateFrom: string;
  dateTo: string;
  query: string;
  product: string;
};

export function migratedReportExportPath(category: MigratedReportCategory, locale: LocaleCode,
  filters: MigratedReportExportFilters) {
  const params = new URLSearchParams({ category, locale });
  for (const key of ["dateFrom", "dateTo", "query", "product"] as const) {
    const value = filters[key].trim();
    if (value) params.set(key, value);
  }
  return `/migration-history/documents/export?${params}`;
}

export function exportMigratedReport(category: MigratedReportCategory, locale: LocaleCode,
  filters: MigratedReportExportFilters, token: string, signal?: AbortSignal) {
  return apiRequest<Blob>(migratedReportExportPath(category, locale, filters), {
    token, signal, responseType: "blob"
  });
}
