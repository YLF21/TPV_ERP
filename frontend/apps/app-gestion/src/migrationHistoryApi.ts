import { ApiError, apiBaseUrl, apiRequest, type LocaleCode } from "@tpverp/app-common";

export type MigrationHistoryCategory = "VENTA" | "COMPRA";

export type MigrationHistoryFilters = {
  category: MigrationHistoryCategory;
  dateFrom: string;
  dateTo: string;
  query: string;
  product: string;
};

export type MigrationHistoryDocument = {
  id: string;
  number: string | null;
  date: string;
  partyName: string | null;
  total: number | string;
  cancelled: boolean;
};

export type MigrationHistoryLine = {
  position: number;
  code: string | null;
  name: string | null;
  quantity: number | string | null;
  total: number | string | null;
  unitPrice?: number | string | null;
  discountPercent?: number | string | null;
  taxPercent?: number | string | null;
  surchargePercent?: number | string | null;
  base?: number | string | null;
  tax?: number | string | null;
  surcharge?: number | string | null;
  barcode?: string | null;
};

export type MigrationHistoryDetail = {
  document: MigrationHistoryDocument;
  lines: MigrationHistoryLine[];
  taxes?: Record<string, string>[];
  source?: Record<string, string>;
};

export type MigrationHistoryTotals = {
  documents: number;
  countedDocuments: number;
  total: string;
};

export type MigrationHistoryPage = {
  items: MigrationHistoryDocument[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
};

export const migrationHistoryPageSize = 50;

export function migrationHistoryQuery(
  filters: MigrationHistoryFilters,
  page?: number,
  locale?: LocaleCode,
) {
  const query = new URLSearchParams({ category: filters.category });
  if (filters.dateFrom) query.set("dateFrom", filters.dateFrom);
  if (filters.dateTo) query.set("dateTo", filters.dateTo);
  if (filters.query.trim()) query.set("query", filters.query.trim());
  if (filters.product.trim()) query.set("product", filters.product.trim());
  if (page !== undefined) {
    query.set("page", String(page));
    query.set("size", String(migrationHistoryPageSize));
  }
  if (locale) query.set("locale", locale);
  return query.toString();
}

export function loadMigrationHistoryDocuments(
  filters: MigrationHistoryFilters,
  page: number,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<MigrationHistoryPage>(
    `/migration-history/documents?${migrationHistoryQuery(filters, page)}`,
    { token },
  );
}

export function loadMigrationHistoryDetail(
  documentId: string,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<MigrationHistoryDetail>(
    `/migration-history/documents/${encodeURIComponent(documentId)}`,
    { token },
  );
}

export function loadMigrationHistoryTotals(
  filters: MigrationHistoryFilters,
  token?: string,
  request: typeof apiRequest = apiRequest,
) {
  return request<MigrationHistoryTotals>(
    `/migration-history/totals?${migrationHistoryQuery(filters)}`,
    { token },
  );
}

export async function exportMigrationHistoryExcel(
  filters: MigrationHistoryFilters,
  locale: LocaleCode,
  token?: string,
  fetcher: typeof fetch = fetch,
) {
  const response = await fetcher(
    `${apiBaseUrl}/migration-history/documents/export?${migrationHistoryQuery(filters, undefined, locale)}`,
    { headers: token ? { Authorization: `Bearer ${token}` } : undefined },
  );
  if (!response.ok) {
    throw new ApiError(response.statusText || "migration_history_export_failed", response.status);
  }
  return new Uint8Array(await response.arrayBuffer());
}

export async function saveMigrationHistoryExcel(bytes: Uint8Array) {
  const fileName = "migracion-datos.xlsx";
  if (window.tpvDesktop?.reports) {
    const result = await window.tpvDesktop.reports.saveFile({
      defaultFileName: fileName,
      filters: [{ name: "Excel", extensions: ["xlsx"] }],
      bytes,
    });
    if (!result.ok) throw new Error(result.message);
    if (result.canceled) return false;
    return true;
  }
  const blob = new Blob([bytes.slice().buffer as ArrayBuffer], {
    type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = fileName;
  link.click();
  URL.revokeObjectURL(url);
  return true;
}
