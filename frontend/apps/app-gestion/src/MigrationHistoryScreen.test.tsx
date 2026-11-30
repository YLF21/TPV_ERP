// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import type { UserSession } from "@tpverp/app-common";
import {
  canReadMigrationHistory,
  MigrationHistoryScreen,
  readableMigrationHistoryCategories,
} from "./MigrationHistoryScreen";
import * as api from "./migrationHistoryApi";

vi.mock("./migrationHistoryApi", async (importOriginal) => {
  const original = await importOriginal<typeof import("./migrationHistoryApi")>();
  return {
    ...original,
    loadMigrationHistoryDocuments: vi.fn(),
    loadMigrationHistoryDetail: vi.fn(),
    loadMigrationHistoryTotals: vi.fn(),
    exportMigrationHistoryExcel: vi.fn(),
    saveMigrationHistoryExcel: vi.fn(),
  };
});
vi.mock("./OpeningDebtsPanel", async (importOriginal) => {
  const original = await importOriginal<typeof import("./OpeningDebtsPanel")>();
  return { ...original, OpeningDebtsPanel: () => <div>Opening debts panel</div> };
});

const document: api.MigrationHistoryDocument = {
  id: "document-1",
  number: "F-104",
  date: "2025-06-15",
  partyName: "Cliente Uno",
  total: 12.1,
  cancelled: false,
};

const page: api.MigrationHistoryPage = {
  items: [document],
  page: 0,
  size: 50,
  totalElements: 1,
  totalPages: 1,
};

const detail: api.MigrationHistoryDetail = {
  document,
  lines: [{
    position: 1,
    code: "P-10",
    name: "Café molido",
    quantity: 2,
    total: 12.1,
  }],
  taxes: [{ IVA: "21.0000", REQ: "0.0000", BaseImponible: "10.0000", ImporteIVA: "2.1000", ImporteREQ: "0.0000", SubTotal: "12.1000" }],
};

function session(permissions: UserSession["permissions"]): UserSession {
  return {
    username: "manager",
    displayName: "MANAGER",
    accessToken: "token",
    permissions,
  };
}

beforeEach(() => {
  vi.mocked(api.loadMigrationHistoryDocuments).mockResolvedValue(page);
  vi.mocked(api.loadMigrationHistoryDetail).mockResolvedValue(detail);
  vi.mocked(api.loadMigrationHistoryTotals).mockResolvedValue({ documents: 1, countedDocuments: 1, total: "12.1000" });
  vi.mocked(api.exportMigrationHistoryExcel).mockResolvedValue(new Uint8Array([1, 2, 3]));
  vi.mocked(api.saveMigrationHistoryExcel).mockResolvedValue(true);
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

describe("MigrationHistoryScreen", () => {
  it("distinguishes a missing recorded subtotal from an actual zero without changing the document total", async () => {
    vi.mocked(api.loadMigrationHistoryDetail).mockResolvedValue({
      ...detail,
      document: { ...document, total: "38.4321" },
      lines: [
        { position: 1, code: "P1", name: "Sin subtotal", quantity: "2.50", total: null },
        { position: 2, code: "P2", name: "Subtotal cero", quantity: "1", total: "0.0000" },
      ],
    });
    render(<MigrationHistoryScreen locale="es" session={session(["APP_GESTION_ACCESS", "GESTION_VENTAS"])} t={(key) => key} />);
    const missing = (await screen.findByText("Sin subtotal")).closest("tr");
    const zero = screen.getByText("Subtotal cero").closest("tr");
    expect(missing?.cells[3].textContent).toBe("—");
    expect(zero?.cells[3].textContent).toBe("0,0000 €");
    expect(screen.getByText("38,4321 €")).not.toBeNull();
  });

  it("loads the sales history and shows the selected document product lines", async () => {
    render(
      <MigrationHistoryScreen
        locale="es"
        session={session(["APP_GESTION_ACCESS", "GESTION_VENTAS"])}
        t={(key) => key}
      />,
    );

    expect(await screen.findByText("Cliente Uno")).not.toBeNull();
    expect(await screen.findByText("Café molido")).not.toBeNull();
    expect(screen.getByText("migrationHistory.taxBreakdown")).not.toBeNull();
    expect(await screen.findByText("12,1000 €")).not.toBeNull();
    expect(api.loadMigrationHistoryDocuments).toHaveBeenCalledWith(
      expect.objectContaining({ category: "VENTA" }),
      0,
      "token",
    );
    expect(api.loadMigrationHistoryDetail).toHaveBeenCalledWith("document-1", "token");
    expect(api.loadMigrationHistoryTotals).toHaveBeenCalledWith(expect.objectContaining({ category: "VENTA" }), "token");
  });

  it("switches between the sales and purchase tabs", async () => {
    render(
      <MigrationHistoryScreen
        locale="es"
        session={session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"])}
        t={(key) => key}
      />,
    );
    await screen.findByText("Cliente Uno");

    fireEvent.click(screen.getByRole("tab", { name: "migrationHistory.purchases" }));

    await waitFor(() => expect(api.loadMigrationHistoryDocuments).toHaveBeenLastCalledWith(
      expect.objectContaining({ category: "COMPRA" }),
      0,
      "token",
    ));
    expect(screen.queryByText("migrationHistory.historicalSalesTotal")).toBeNull();
  });

  it("opens directly on purchases for a purchase-only reader", async () => {
    render(
      <MigrationHistoryScreen
        locale="es"
        session={session(["APP_GESTION_ACCESS", "GESTION_ALMACEN"])}
        t={(key) => key}
      />,
    );

    await screen.findByText("Cliente Uno");
    expect(screen.queryByRole("tab", { name: "migrationHistory.sales" })).toBeNull();
    expect(screen.getByRole("tab", { name: "migrationHistory.purchases" })).not.toBeNull();
    expect(api.loadMigrationHistoryDocuments).toHaveBeenCalledWith(
      expect.objectContaining({ category: "COMPRA" }),
      0,
      "token",
    );
    expect(api.loadMigrationHistoryTotals).not.toHaveBeenCalled();
  });

  it("opens debts without requesting inaccessible sales history for a receivables-only reader", () => {
    render(<MigrationHistoryScreen locale="es"
      session={session(["APP_GESTION_ACCESS", "CUSTOMER_RECEIVABLES_READ"])} t={(key) => key} />);
    expect(screen.getByText("Opening debts panel")).not.toBeNull();
    expect(screen.queryByRole("tab", { name: "migrationHistory.sales" })).toBeNull();
    expect(api.loadMigrationHistoryDocuments).not.toHaveBeenCalled();
    expect(api.loadMigrationHistoryTotals).not.toHaveBeenCalled();
  });

  it("applies the date, general and product filters", async () => {
    render(
      <MigrationHistoryScreen
        locale="es"
        session={session(["APP_GESTION_ACCESS", "GESTION_VENTAS"])}
        t={(key) => key}
      />,
    );
    await screen.findByText("Cliente Uno");

    fireEvent.change(screen.getByLabelText("migrationHistory.dateFrom"), { target: { value: "2025-01-01" } });
    fireEvent.change(screen.getByLabelText("migrationHistory.dateTo"), { target: { value: "2025-12-31" } });
    fireEvent.change(screen.getByLabelText("migrationHistory.generalSearch"), { target: { value: "  F-104  " } });
    fireEvent.change(screen.getByLabelText("migrationHistory.productSearch"), { target: { value: "  café  " } });
    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.apply" }));

    await waitFor(() => expect(api.loadMigrationHistoryDocuments).toHaveBeenLastCalledWith({
      category: "VENTA",
      dateFrom: "2025-01-01",
      dateTo: "2025-12-31",
      query: "F-104",
      product: "café",
    }, 0, "token"));
  });

  it("exports the complete filtered result to Excel", async () => {
    render(
      <MigrationHistoryScreen
        locale="en"
        session={session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"])}
        t={(key) => key}
      />,
    );
    await screen.findByText("Cliente Uno");

    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.exportExcel" }));

    await waitFor(() => expect(api.exportMigrationHistoryExcel).toHaveBeenCalledWith(
      expect.objectContaining({ category: "VENTA" }),
      "en",
      "token",
    ));
    expect(api.saveMigrationHistoryExcel).toHaveBeenCalledWith(new Uint8Array([1, 2, 3]));
  });

  it("treats cancelling the save dialog as a neutral result", async () => {
    vi.mocked(api.saveMigrationHistoryExcel).mockResolvedValue(false);
    render(
      <MigrationHistoryScreen
        locale="es"
        session={session(["APP_GESTION_ACCESS", "GESTION_VENTAS"])}
        t={(key) => key}
      />,
    );
    await screen.findByText("Cliente Uno");

    const exportButton = screen.getByRole("button", { name: "migrationHistory.exportExcel" });
    fireEvent.click(exportButton);

    await waitFor(() => expect(api.saveMigrationHistoryExcel).toHaveBeenCalled());
    await waitFor(() => expect(exportButton.hasAttribute("disabled")).toBe(false));
    expect(screen.queryByText("migrationHistory.exportSuccess")).toBeNull();
    expect(screen.queryByText("migrationHistory.exportError")).toBeNull();
  });

  it("matches the backend read permission boundary", () => {
    expect(canReadMigrationHistory(session(["ADMIN"]))).toBe(true);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS", "GESTION_VENTAS"]))).toBe(true);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS", "CUSTOMER_RECEIVABLES_READ"]))).toBe(true);
    expect(canReadMigrationHistory(session(["CUSTOMER_RECEIVABLES_READ"]))).toBe(false);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"]))).toBe(true);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS", "GESTION_PRODUCTO"]))).toBe(true);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS", "GESTION_ALMACEN"]))).toBe(true);
    expect(canReadMigrationHistory(session(["GESTION_VENTAS"]))).toBe(false);
    expect(canReadMigrationHistory(session(["APP_GESTION_ACCESS"]))).toBe(false);
    expect(readableMigrationHistoryCategories(
      session(["APP_GESTION_ACCESS", "GESTION_VENTAS"]),
    )).toEqual(["VENTA"]);
    expect(readableMigrationHistoryCategories(
      session(["APP_GESTION_ACCESS", "GESTION_ALMACEN"]),
    )).toEqual(["COMPRA"]);
    expect(readableMigrationHistoryCategories(
      session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"]),
    )).toEqual(["VENTA", "COMPRA"]);
  });
});
