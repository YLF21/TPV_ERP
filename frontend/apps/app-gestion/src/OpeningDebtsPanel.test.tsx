// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import type { UserSession } from "@tpverp/app-common";
import * as common from "@tpverp/app-common";
import * as cashSessions from "../../../packages/app-common/src/sale/cashSessions";
import { canPayOpeningDebts, canReadOpeningDebts, OpeningDebtsPanel } from "./OpeningDebtsPanel";
import * as api from "./openingDebtsApi";

vi.mock("./openingDebtsApi", async (importOriginal) => {
  const original = await importOriginal<typeof import("./openingDebtsApi")>();
  return { ...original, loadOpeningDebts: vi.fn(), loadOpeningDebtPaymentMethods: vi.fn(), payOpeningDebt: vi.fn() };
});
vi.mock("@tpverp/app-common", async (importOriginal) => {
  const original = await importOriginal<typeof import("@tpverp/app-common")>();
  return { ...original, loadSalesOperationSecurity: vi.fn() };
});
vi.mock("../../../packages/app-common/src/sale/cashSessions", async (importOriginal) => {
  const original = await importOriginal<typeof import("../../../packages/app-common/src/sale/cashSessions")>();
  return { ...original, loadCashSessionReadiness: vi.fn() };
});

const debt: api.OpeningDebt = { id: "debt-1", partyId: "party-1", partyName: "Cliente Uno", sourceReference: "T-1",
  supplier: false, date: "2025-06-15", status: "PENDIENTE", opening: "12.10", paid: "0.00", outstanding: "12.10", version: 0 };
const cash = { id: "cash-1", companyId: "company", name: "EFECTIVO", protectedMethod: true, active: true, requiresReference: false, opensCashDrawer: true };
const transfer = { id: "transfer-1", companyId: "company", name: "TRANSFERENCIA", protectedMethod: true, active: true, requiresReference: true, opensCashDrawer: false };
const card = { id: "card-1", companyId: "company", name: "TARJETA", protectedMethod: true, active: true, requiresReference: false, opensCashDrawer: false };
function session(permissions: UserSession["permissions"]): UserSession {
  return { username: "operator", displayName: "Operator", permissions, accessToken: "token" };
}
beforeEach(() => {
  vi.mocked(api.loadOpeningDebts).mockResolvedValue([debt]);
  vi.mocked(api.loadOpeningDebtPaymentMethods).mockResolvedValue([cash, transfer, card]);
  vi.mocked(api.payOpeningDebt).mockResolvedValue({ paymentId: "payment-1", debt: { ...debt, status: "PAGADO", paid: "12.10", outstanding: "0.00" } });
  vi.mocked(common.loadSalesOperationSecurity).mockResolvedValue({ storeId: "store", version: 1, operations: [{
    code: "CASH_MOVEMENT", category: "CASH", shortcuts: [], permissions: ["CASH_MOVE"],
    defaultRequirePermission: true, defaultRequirePassword: true, requirePermission: true,
    requirePassword: true, customized: false,
  }] });
  vi.mocked(cashSessions.loadCashSessionReadiness).mockResolvedValue({ cashSessionRequired: true,
    open: true, session: null, requireWithdrawalBreakdown: false, withdrawalDenominations: [10, 2, 0.1] });
  vi.stubGlobal("crypto", { randomUUID: vi.fn().mockReturnValue("00000000-0000-4000-8000-000000000001") });
});
afterEach(() => { cleanup(); vi.clearAllMocks(); vi.unstubAllGlobals(); });

describe("opening debts panel", () => {
  it("enforces customer read/pay and supplier admin visibility", async () => {
    expect(canReadOpeningDebts(session(["CUSTOMER_RECEIVABLES_READ"]))).toBe(true);
    expect(canPayOpeningDebts(session(["CUSTOMER_RECEIVABLES_READ"]))).toBe(false);
    expect(canReadOpeningDebts(session(["CUSTOMER_RECEIVABLES_PAY"]))).toBe(false);
    render(<OpeningDebtsPanel locale="es" session={session(["CUSTOMER_RECEIVABLES_READ"])} t={(key) => key} />);
    expect((await screen.findAllByText("Cliente Uno")).length).toBeGreaterThan(0);
    expect(screen.queryByRole("tab", { name: "migrationHistory.supplierDebts" })).toBeNull();
    expect(screen.queryByText("migrationHistory.debtRegisterPayment")).toBeNull();
    expect(api.loadOpeningDebtPaymentMethods).not.toHaveBeenCalled();
  });

  it("requires transfer evidence and confirms exact payment without creating a sale", async () => {
    render(<OpeningDebtsPanel locale="es" session={session(["ADMIN"])} t={(key) => key} />);
    expect((await screen.findAllByText("Cliente Uno")).length).toBeGreaterThan(0);
    await waitFor(() => expect(screen.getByRole("option", { name: "TRANSFERENCIA" })).not.toBeNull());
    expect(screen.queryByRole("option", { name: "TARJETA" })).toBeNull();
    fireEvent.change(screen.getByLabelText("migrationHistory.debtMethod"), { target: { value: "transfer-1" } });
    fireEvent.change(screen.getByLabelText("migrationHistory.debtAmount"), { target: { value: "12.10" } });
    expect((screen.getByRole("button", { name: "migrationHistory.debtReviewPayment" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("migrationHistory.debtReference"), { target: { value: "TR-1" } });
    fireEvent.change(screen.getByLabelText("migrationHistory.transferDate"), { target: { value: "2026-09-26" } });
    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.debtReviewPayment" }));
    expect(api.payOpeningDebt).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.debtConfirmPayment" }));
    await waitFor(() => expect(api.payOpeningDebt).toHaveBeenCalledWith("customers", "debt-1", {
      requestId: "00000000-0000-4000-8000-000000000001", methodId: "transfer-1", amount: "12.10", reference: "TR-1", transferDate: "2026-09-26",
    }, "token"));
    expect(await screen.findByText("migrationHistory.debtPaymentSuccess")).not.toBeNull();
  });

  it("uses cash movement authorization for a supplier cash settlement", async () => {
    vi.mocked(api.loadOpeningDebts).mockImplementation(async (party) => party === "suppliers"
      ? [{ ...debt, id: "supplier-debt", partyName: "Proveedor Uno", supplier: true }]
      : [debt]);
    render(<OpeningDebtsPanel locale="es" session={session(["ADMIN"])} terminalContext={{ storeName: "Tienda", terminalCode: "001", terminalId: "terminal-1" }} t={(key) => key} />);
    fireEvent.click(screen.getByRole("tab", { name: "migrationHistory.supplierDebts" }));
    expect((await screen.findAllByText("Proveedor Uno")).length).toBeGreaterThan(0);
    await waitFor(() => expect(screen.getByRole("option", { name: "EFECTIVO" })).not.toBeNull());
    fireEvent.change(screen.getByLabelText("migrationHistory.debtMethod"), { target: { value: "cash-1" } });
    await waitFor(() => expect(cashSessions.loadCashSessionReadiness).toHaveBeenCalledWith("terminal-1", "token"));
    fireEvent.change(screen.getByLabelText("migrationHistory.debtAmount"), { target: { value: "12.10" } });
    await waitFor(() => expect(screen.getByLabelText("Tu contraseña")).not.toBeNull());
    expect((screen.getByRole("button", { name: "migrationHistory.debtReviewPayment" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Tu contraseña"), { target: { value: "secret" } });
    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.debtReviewPayment" }));
    fireEvent.click(screen.getByRole("button", { name: "migrationHistory.debtConfirmPayment" }));
    await waitFor(() => expect(api.payOpeningDebt).toHaveBeenCalledWith("suppliers", "supplier-debt", {
      requestId: "00000000-0000-4000-8000-000000000001", methodId: "cash-1", amount: "12.10",
      reference: null, transferDate: null, denominations: [], authorizerPassword: "secret",
    }, "token"));
  });
});
