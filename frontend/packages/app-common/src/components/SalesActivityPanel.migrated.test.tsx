// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import type { apiRequest } from "../api/client";
import { SalesActivityPanel } from "./SalesActivityPanel";

const today = "2026-09-22";
afterEach(() => { cleanup(); localStorage.clear(); });

it("marks a historical activity row and opens only its read-only detail on keyboard/double-click", async () => {
  const request = vi.fn(async (path: string) => {
    if (path === "/sales-activity/filter-options") return { earliestDate: today, currentDate: today };
    if (path === "/document-reports/migrated/history-1") return {
      document: { id: "history-1", number: "ORIG-7", date: today, partyName: "Cliente", total: "25.00" }, lines: []
    };
    if (path.includes("/by-day?")) return { items: [{ date: today, ticketCount: 0, invoiceCount: 0, total: "0" }],
      hasMore: false, ticketCount: 0, invoiceCount: 0, total: "0", dateFrom: today, dateTo: today, currentDate: today };
    return { items: [{ id: "history-1", date: today, occurredAt: null, ticketNumber: "ORIG-7", invoiceNumber: "",
      userName: "", paymentMethods: [], kind: "SALE", status: "HISTORICO", total: "25.00", includedInAggregates: false }],
      hasMore: false, ticketCount: 0, invoiceCount: 0, total: "0", dateFrom: today, dateTo: today, currentDate: today };
  });
  const { container } = render(<SalesActivityPanel app="venta" mode="documents" locale="es" username="historical-test"
    token="token" terminalContext={{ storeName: "Demo", terminalCode: "01" }} request={request as unknown as typeof apiRequest} />);
  await screen.findByRole("button", { name: "Por documento" });
  fireEvent.click(screen.getByRole("button", { name: "Por documento" }));
  const row = await waitFor(() => {
    const value = container.querySelector<HTMLTableRowElement>("tr.sales-document-row--migrated");
    expect(value).not.toBeNull();
    return value!;
  });
  expect(row).toHaveTextContent("Migrado");
  fireEvent.keyDown(row, { key: "Enter" });
  await waitFor(() => expect(request).toHaveBeenCalledWith("/document-reports/migrated/history-1", { token: "token" }));
  expect(screen.getByRole("dialog", { name: "Documento migrado" })).toBeInTheDocument();
  fireEvent.click(screen.getByRole("button", { name: "Cerrar" }));
  fireEvent.doubleClick(row);
  await waitFor(() => expect(screen.getByRole("dialog", { name: "Documento migrado" })).toBeInTheDocument());
});

it("shows migrated sales separately in the global daily summary, not in cashier or user blocks", async () => {
  const request = vi.fn(async (path: string) => {
    if (path === "/sales-activity/filter-options") return { earliestDate: today, currentDate: today };
    return { storeId: "store", companyName: "Demo", storeCode: "01", date: today,
      netSalesTotal: "125.00", paymentMethods: [{ method: "EFECTIVO", operationCount: 1, amount: "100.00" }],
      counts: { sales: 2, returns: 0, cancelled: 0, pending: 0 },
      migratedSales: { total: "25.00", sales: 1, returns: 0, cancelled: 0 }, users: [] };
  });
  render(<SalesActivityPanel app="venta" mode="daily" locale="es" username="historical-daily"
    token="token" terminalContext={{ storeName: "Demo", terminalCode: "01" }} request={request as unknown as typeof apiRequest} />);
  const label = await screen.findByText("Ventas migradas (sin desglose de cobro)");
  expect(label.closest(".sales-daily-block--primary")).toHaveTextContent("25,00");
  expect(screen.queryByText("25,00 €", { selector: ".sales-daily-authoritative *" })).not.toBeInTheDocument();
});
