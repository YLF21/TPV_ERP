// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import type { UserSession } from "../types";
import * as common from "../sale/operationSecurity";
import * as cashSessions from "../sale/cashSessions";
import { canPayOpeningDebts, canReadOpeningDebts, OpeningDebtsPanel } from "./OpeningDebtsPanel";
import * as api from "./openingDebtsApi";

vi.mock("./openingDebtsApi", async (importOriginal) => {
  const original = await importOriginal<typeof import("./openingDebtsApi")>();
  return { ...original, loadOpeningDebts: vi.fn(), loadOpeningDebtPaymentMethods: vi.fn(), payOpeningDebt: vi.fn() };
});
vi.mock("../sale/operationSecurity", async (importOriginal) => {
  const original = await importOriginal<typeof import("../sale/operationSecurity")>();
  return { ...original, loadSalesOperationSecurity: vi.fn() };
});
vi.mock("../sale/cashSessions", async (importOriginal) => {
  const original = await importOriginal<typeof import("../sale/cashSessions")>();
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
    render(<OpeningDebtsPanel party="customers" partyId="party-1" partyName="Cliente Uno" locale="es" session={session(["CUSTOMER_RECEIVABLES_READ"])} t={(key) => key} />);
    expect((await screen.findAllByText("Cliente Uno")).length).toBeGreaterThan(0);
    expect(screen.queryByRole("tab", { name: "openingDebts.supplierDebts" })).toBeNull();
    expect(screen.queryByText("openingDebts.registerCollection")).toBeNull();
    expect(api.loadOpeningDebtPaymentMethods).not.toHaveBeenCalled();
  });

  it("requires transfer evidence and confirms exact payment without creating a sale", async () => {
    render(<OpeningDebtsPanel party="customers" partyId="party-1" partyName="Cliente Uno" locale="es" session={session(["ADMIN"])} t={(key) => key} />);
    expect((await screen.findAllByText("Cliente Uno")).length).toBeGreaterThan(0);
    await waitFor(() => expect(screen.getByRole("option", { name: "TRANSFERENCIA" })).not.toBeNull());
    expect(screen.queryByRole("option", { name: "TARJETA" })).toBeNull();
    fireEvent.change(screen.getByLabelText("openingDebts.debtMethod"), { target: { value: "transfer-1" } });
    fireEvent.change(screen.getByLabelText("openingDebts.debtAmount"), { target: { value: "12.10" } });
    expect((screen.getByRole("button", { name: "openingDebts.reviewCollection" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("openingDebts.debtReference"), { target: { value: "TR-1" } });
    fireEvent.change(screen.getByLabelText("openingDebts.transferDate"), { target: { value: "2026-09-26" } });
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.reviewCollection" }));
    expect(api.payOpeningDebt).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.confirmCollection" }));
    await waitFor(() => expect(api.payOpeningDebt).toHaveBeenCalledWith("customers", "party-1", "debt-1", {
      requestId: "00000000-0000-4000-8000-000000000001", methodId: "transfer-1", amount: "12.10", reference: "TR-1", transferDate: "2026-09-26",
    }, "token"));
    expect(await screen.findByText("openingDebts.collectionSuccess")).not.toBeNull();
  });

  it("uses cash movement authorization for a supplier cash settlement", async () => {
    vi.mocked(api.loadOpeningDebts).mockImplementation(async (party) => party === "suppliers"
      ? [{ ...debt, id: "supplier-debt", partyName: "Proveedor Uno", supplier: true }]
      : [debt]);
    render(<OpeningDebtsPanel party="suppliers" partyId="party-1" partyName="Proveedor Uno" locale="es" session={session(["ADMIN"])} terminalContext={{ storeName: "Tienda", terminalCode: "001", terminalId: "terminal-1" }} t={(key) => key} />);
    expect((await screen.findAllByText("Proveedor Uno")).length).toBeGreaterThan(0);
    await waitFor(() => expect(screen.getByRole("option", { name: "EFECTIVO" })).not.toBeNull());
    fireEvent.change(screen.getByLabelText("openingDebts.debtMethod"), { target: { value: "cash-1" } });
    await waitFor(() => expect(cashSessions.loadCashSessionReadiness).toHaveBeenCalledWith("terminal-1", "token"));
    fireEvent.change(screen.getByLabelText("openingDebts.debtAmount"), { target: { value: "12.10" } });
    await waitFor(() => expect(screen.getByLabelText("Tu contraseña")).not.toBeNull());
    expect((screen.getByRole("button", { name: "openingDebts.reviewPayment" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.change(screen.getByLabelText("Tu contraseña"), { target: { value: "secret" } });
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.reviewPayment" }));
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.confirmPayment" }));
    await waitFor(() => expect(api.payOpeningDebt).toHaveBeenCalledWith("suppliers", "party-1", "supplier-debt", {
      requestId: "00000000-0000-4000-8000-000000000001", methodId: "cash-1", amount: "12.10",
      reference: null, transferDate: null, denominations: [], authorizerPassword: "secret",
    }, "token"));
  });
});

function renderCustomer(partyId = "party-1") {
  return <OpeningDebtsPanel party="customers" partyId={partyId} partyName={partyId === "party-1" ? "Cliente Uno" : "Cliente Dos"}
    locale="es" session={session(["ADMIN"])} t={(key) => key} />;
}
async function prepareCollection(amount = "12,10") {
  await screen.findByRole("option", { name: "EFECTIVO" });
  fireEvent.change(screen.getByLabelText("openingDebts.debtMethod"), { target: { value: "cash-1" } });
  fireEvent.change(screen.getByLabelText("openingDebts.debtAmount"), { target: { value: amount } });
  fireEvent.click(screen.getByRole("button", { name: "openingDebts.reviewCollection" }));
}

describe("party-scoped debt safety", () => {
  it.each(([[], ["CUSTOMER_RECEIVABLES_PAY"], ["SUPPLIERS_WRITE"]] as UserSession["permissions"][]).map(permissions => ({ permissions })))("does not request debts without read authorization: $permissions", ({ permissions }) => {
    render(<OpeningDebtsPanel party="customers" partyId="party-1" partyName="Cliente Uno" locale="es" session={session(permissions)} t={(key) => key} />);
    expect(api.loadOpeningDebts).not.toHaveBeenCalled();
  });

  it("keeps supplier reads and payments restricted to administrators", () => {
    const operator = session(["CUSTOMER_RECEIVABLES_READ", "CUSTOMER_RECEIVABLES_PAY", "SUPPLIERS_WRITE"]);
    expect(canReadOpeningDebts(operator, "suppliers")).toBe(false);
    expect(canPayOpeningDebts(operator, "suppliers")).toBe(false);
    render(<OpeningDebtsPanel party="suppliers" partyId="party-1" partyName="Proveedor" locale="es" session={operator} t={(key) => key} />);
    expect(api.loadOpeningDebts).not.toHaveBeenCalled();
  });

  it.each([{ partyId: "another" }, { supplier: true }])("rejects unrelated debt rows: %s", async (foreign) => {
    vi.mocked(api.loadOpeningDebts).mockResolvedValue([{ ...debt, ...foreign }]);
    render(renderCustomer());
    await screen.findByText("openingDebts.debtLoadError");
    expect(screen.queryByText("T-1")).toBeNull();
    expect(api.payOpeningDebt).not.toHaveBeenCalled();
  });

  it("ignores a late response from the previous party", async () => {
    let resolveOld!: (rows: api.OpeningDebt[]) => void;
    vi.mocked(api.loadOpeningDebts).mockImplementation((_party, id) => id === "party-1"
      ? new Promise((resolve) => { resolveOld = resolve; })
      : Promise.resolve([{ ...debt, id: "debt-2", partyId: "party-2", sourceReference: "T-2" }]));
    const view = render(renderCustomer());
    view.rerender(renderCustomer("party-2"));
    await screen.findAllByText("T-2");
    await act(async () => resolveOld([debt]));
    expect(screen.queryByText("T-1")).toBeNull();
    expect(api.loadOpeningDebts).toHaveBeenLastCalledWith("customers", "party-2", 0, "token");
  });

  it("retains the request ID after a lost response and accepts decimal commas", async () => {
    vi.mocked(api.payOpeningDebt).mockRejectedValueOnce(new Error("network"));
    render(renderCustomer());
    await prepareCollection("12,1");
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.confirmCollection" }));
    await screen.findByText("openingDebts.debtPaymentError");
    fireEvent.click(screen.getByRole("button", { name: "T-1" }));
    fireEvent.change(screen.getByLabelText("openingDebts.debtAmount"), { target: { value: "12,10" } });
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.reviewCollection" }));
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.confirmCollection" }));
    await screen.findByText("openingDebts.collectionSuccess");
    const calls = vi.mocked(api.payOpeningDebt).mock.calls;
    expect(calls).toHaveLength(2);
    expect(calls[0][3].requestId).toBe(calls[1][3].requestId);
    expect(calls[1][3].amount).toBe("12.10");
    expect(screen.queryByRole("button", { name: "openingDebts.reviewCollection" })).toBeNull();
  });

  it("clears payment evidence and confirmation when moving to another page", async () => {
    vi.mocked(api.loadOpeningDebts).mockResolvedValue(Array.from({ length: 50 }, (_, index) => ({ ...debt, id: `debt-${index}`, sourceReference: `T-${index}` })));
    render(renderCustomer());
    await prepareCollection();
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.next" }));
    await waitFor(() => expect(api.loadOpeningDebts).toHaveBeenLastCalledWith("customers", "party-1", 50, "token"));
    expect((screen.getByLabelText("openingDebts.debtAmount") as HTMLInputElement).value).toBe("");
    expect(screen.queryByRole("button", { name: "openingDebts.confirmCollection" })).toBeNull();
  });

  it("blocks double submissions and keeps pending payment controls disabled", async () => {
    let resolvePayment!: (value: api.OpeningDebtPaymentResult) => void;
    vi.mocked(api.payOpeningDebt).mockImplementation(() => new Promise(resolve => { resolvePayment = resolve; }));
    render(renderCustomer());
    await prepareCollection();
    const button = screen.getByRole("button", { name: "openingDebts.confirmCollection" });
    fireEvent.click(button); fireEvent.click(button);
    expect(api.payOpeningDebt).toHaveBeenCalledTimes(1);
    expect((screen.getByLabelText("openingDebts.debtAmount").closest("fieldset") as HTMLFieldSetElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: "openingDebts.next" }) as HTMLButtonElement).disabled).toBe(true);
    await act(async () => resolvePayment({ paymentId: "payment", debt: { ...debt, status: "PAGADO", paid: "12.10", outstanding: "0.00" } }));
  });
});

describe("settlement validation", () => {
  it.each(["12.11", "1.001", "0", "-1", "1e1"])("rejects an invalid or excessive amount %s", async amount => {
    render(renderCustomer());
    await prepareCollection(amount);
    expect((screen.getByRole("button", { name: "openingDebts.reviewCollection" }) as HTMLButtonElement).disabled).toBe(true);
    expect(api.payOpeningDebt).not.toHaveBeenCalled();
  });

  it.each([{ open: false, requireWithdrawalBreakdown: false }, { open: true, requireWithdrawalBreakdown: true }])("requires an open drawer and mandatory cash breakdown: %s", async readiness => {
    vi.mocked(api.loadOpeningDebts).mockResolvedValue([{ ...debt, supplier: true }]);
    vi.mocked(cashSessions.loadCashSessionReadiness).mockResolvedValue({ ...readiness, cashSessionRequired: true, session: null, withdrawalDenominations: [10, 2, 0.1] });
    render(<OpeningDebtsPanel party="suppliers" partyId="party-1" partyName="Proveedor" locale="es" session={session(["ADMIN"])}
      terminalContext={{ storeName: "Tienda", terminalCode: "001", terminalId: "terminal-1" }} t={key => key} />);
    await screen.findByRole("option", { name: "EFECTIVO" });
    fireEvent.change(screen.getByLabelText("openingDebts.debtMethod"), { target: { value: "cash-1" } });
    fireEvent.change(screen.getByLabelText("openingDebts.debtAmount"), { target: { value: "12.10" } });
    fireEvent.change(await screen.findByLabelText("Tu contraseña"), { target: { value: "secret" } });
    expect((screen.getByRole("button", { name: "openingDebts.reviewPayment" }) as HTMLButtonElement).disabled).toBe(true);
    expect(api.payOpeningDebt).not.toHaveBeenCalled();
  });

  it("rejects a payment response that belongs to a different party", async () => {
    vi.mocked(api.payOpeningDebt).mockResolvedValue({ paymentId: "payment", debt: { ...debt, partyId: "other", partyName: "Foreign", status: "PAGADO" } });
    render(renderCustomer());
    await prepareCollection();
    fireEvent.click(screen.getByRole("button", { name: "openingDebts.confirmCollection" }));
    await screen.findByText("openingDebts.debtPaymentError");
    expect(screen.queryByText("Foreign")).toBeNull();
    expect(screen.queryByText("openingDebts.collectionSuccess")).toBeNull();
  });
});
