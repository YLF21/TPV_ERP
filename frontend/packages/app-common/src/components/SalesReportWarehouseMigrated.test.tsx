// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { SalesReportScreen, formatReportDisplayValue } from "./SalesReportScreen";
import { MigratedDocumentDetailDialog } from "./MigratedDocumentDetailDialog";
import type { LocaleCode } from "../types";

vi.mock("./useScreenConnectionStatus", () => ({
  useScreenConnectionStatus: () => ({ backendLabel: "LOCAL", saasConnected: false })
}));

const today = "2024-01-03";
const empty = { items: [], hasMore: false, nextCursor: null };
const native = {
  document: { id: "native-1", documentType: "ALBARAN_ENTRADA", number: "AE-100", date: today,
    status: "CONFIRMADA", total: "12.00", lines: [{ quantity: "2" }] },
  supplierCode: "PR-1", supplierName: "Proveedor actual", warehouseName: "GENERAL", reportOrigin: "NATIVE",
  historicalDocument: null
};
const migrated = {
  document: null, supplierCode: null, supplierName: "Proveedor legado", warehouseName: null,
  reportOrigin: "MIGRATED",
  historicalDocument: { id: "history-1", documentType: "ALBARAN_ENTRADA", number: "LEG-7",
    date: "2024-01-03", status: "HISTORICO", lineCount: 2, quantity: "5.5", baseTotal: null,
    taxTotal: null, total: "31.25", includedInTotals: false }
};

function fixture() {
  return vi.fn().mockImplementation(async (path: string) => {
    if (path.startsWith("/document-reports/date-options")) return { earliestDate: "2024-01-01", currentDate: today };
    if (path.startsWith("/document-reports/warehouse-inputs/migrated/")) return {
      document: { id: "history-1", number: "LEG-7", date: "2024-01-03", partyName: "Proveedor legado", total: "31.25" },
      lines: [{ position: 1, code: "P-1", name: "Producto anterior", quantity: "5.5", unitPrice: null, total: "31.25" }]
    };
    if (path.startsWith("/document-reports/warehouse-inputs?")) return { ...empty, items: [native, migrated] };
    return empty;
  });
}

function mount(app: "venta" | "gestion", locale: LocaleCode = "es", request = fixture()) {
  const view = render(<SalesReportScreen app={app} locale={locale} request={request}
    initialReport="salesReport.inputDeliveryNotes"
    session={{ username: "reader", displayName: "Reader", accessToken: "token", permissions: ["GESTION_CUENTAS"] }}
    terminalContext={{ storeName: "Tienda", terminalCode: "01" }} onBack={vi.fn()} onLocaleChange={vi.fn()} />);
  return { ...view, request };
}

afterEach(() => { cleanup(); localStorage.clear(); vi.restoreAllMocks(); vi.clearAllMocks(); });

describe("migrated supplier input reports", () => {
  it.each(["venta", "gestion"] as const)("shows native and migrated delivery notes in %s, with original totals and read-only detail", async app => {
    const { container, request } = mount(app);
    expect(await screen.findByText("LEG-7")).toBeVisible();
    const table = container.querySelector(".report-table") as HTMLElement;
    expect(within(table).getByText("AE-100")).toBeVisible();
    const row = within(table).getByText("LEG-7").closest("tr")!;
    expect(row).toHaveTextContent("Migrado");
    expect(row).toHaveTextContent("Proveedor legado");
    expect(row).toHaveTextContent("03/01/2024");
    expect(row).toHaveTextContent("5.5");
    expect(row).toHaveTextContent("31,25 €");
    expect(row).not.toHaveTextContent("0,00 €");
    fireEvent.click(row);
    expect(container.querySelector('button[aria-keyshortcuts="F5"]')).toBeDisabled();
    fireEvent.doubleClick(row);
    const dialog = await screen.findByRole("dialog", { name: "Documento migrado" });
    expect(await within(dialog).findByText("Producto anterior")).toBeVisible();
    expect(within(dialog).getByText("Proveedor")).toBeVisible();
    expect(request).toHaveBeenCalledWith("/document-reports/warehouse-inputs/migrated/history-1", { token: "token" });
    expect(request.mock.calls.some(([path]) => /\/print-document|\/documents\/history-1|\/excel\/warehouse-inputs\/history-1/.test(path))).toBe(false);
    expect(within(dialog).queryByRole("button", { name: /imprimir|exportar|almacén|facturar/i })).toBeNull();
  });

  it("keeps unknown supplier, number, quantity and amount as dashes", async () => {
    const request = fixture();
    const base = request.getMockImplementation()!;
    request.mockImplementation(async (path: string) => path.startsWith("/document-reports/warehouse-inputs?")
      ? { ...empty, items: [{ ...migrated, supplierName: null, historicalDocument: {
        ...migrated.historicalDocument, number: null, quantity: null, total: null
      } }] }
      : base(path));
    const { container } = mount("venta", "es", request);
    await waitFor(() => expect(container.querySelector(".report-table tbody tr")).not.toBeNull());
    const row = container.querySelector(".report-table tbody tr")!;
    expect(row).toHaveTextContent("Migrado");
    expect(row).not.toHaveTextContent("0,00 €");
    expect(row.textContent?.match(/—/g)?.length).toBeGreaterThanOrEqual(5);
    expect(formatReportDisplayValue("globalDiscount", "—", "es")).toBe("—");
  });

  it("keeps supplier invoices separate from delivery notes", async () => {
    const request = fixture();
    const base = request.getMockImplementation()!;
    request.mockImplementation(async (path: string) => path.startsWith("/document-reports/warehouse-inputs?")
      ? { ...empty, items: [native, { ...migrated, historicalDocument: {
        ...migrated.historicalDocument, documentType: "FACTURA_ENTRADA", number: "FAC-OLD"
      } }] }
      : base(path));
    const { container } = render(<SalesReportScreen app="gestion" locale="es" request={request}
      initialReport="salesReport.inputInvoices"
      session={{ username: "reader", displayName: "Reader", accessToken: "token", permissions: ["GESTION_CUENTAS"] }}
      terminalContext={{ storeName: "Tienda", terminalCode: "01" }} onBack={vi.fn()} onLocaleChange={vi.fn()} />);
    expect(await screen.findByText("FAC-OLD")).toBeVisible();
    expect(container.querySelector(".report-table tbody")).not.toHaveTextContent("AE-100");
  });

  it.each([["en", "Supplier"], ["zh", "供应商"]] as const)("labels the supplier in %s", async (locale, label) => {
    const request = fixture();
    render(<MigratedDocumentDetailDialog documentId="history-1" partyKind="supplier" locale={locale}
      token="token" request={request} onClose={vi.fn()} />);
    expect(await screen.findByText("LEG-7")).toBeVisible();
    expect(screen.getByText(label)).toBeVisible();
    expect(screen.queryByText(locale === "en" ? "Customer" : "客户")).toBeNull();
    expect(request).toHaveBeenCalledWith("/document-reports/warehouse-inputs/migrated/history-1", { token: "token" });
  });
});
