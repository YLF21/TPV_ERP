// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { apiRequest } from "../api/client";
import { createTranslator } from "../i18n/LocalizedMessages";
import { PartyDirectoryPanel } from "./PartyDirectoryPanel";
import type { UserSession } from "../types";

vi.mock("../api/client", async (original) => ({ ...await original<typeof import("../api/client")>(), apiRequest: vi.fn() }));
const t = createTranslator("es");
const customer = { id: "customer-1", clientId: "C-001", fiscalName: "Cliente de prueba", documentType: "NIF", documentNumber: "12345678Z", isMember: false, active: true };
const supplier = { id: "supplier-1", supplierId: "P-001", legalName: "Proveedor de prueba", active: true };
const session: UserSession = { username: "test", displayName: "Test", accessToken: "token", permissions: ["CUSTOMERS_READ", "CUSTOMER_RECEIVABLES_READ"] };
beforeEach(() => {
  vi.mocked(apiRequest).mockReset().mockImplementation(async path => {
    if (path === "/customers") return [customer];
    if (path === "/suppliers") return [supplier];
    if (path.startsWith("/customers/management/page")) return { items: [customer], hasMore: false };
    if (path.startsWith("/suppliers/management/page")) return { items: [supplier], hasMore: false };
    if (path === "/suppliers/management/supplier-1") return supplier;
    return [];
  });
});
afterEach(() => { cleanup(); localStorage.clear(); });

describe("opening debts in normal party entry", () => {
  it("opens customer debts from documents without customer write permissions", async () => {
    render(<PartyDirectoryPanel app="gestion" kind="customers" locale="es" session={session} allowSafeRetirement />);
    fireEvent.doubleClick((await screen.findByText(customer.fiscalName)).closest("[role=row]")!);
    const documents = await screen.findByRole("dialog", { name: t("customerDocuments.title") });
    expect(within(documents).getByRole("button", { name: t("customerDocuments.edit") })).toBeDisabled();
    fireEvent.click(within(documents).getByRole("button", { name: t("openingDebts.openingDebts") }));
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith("/opening-debts/customers?partyId=customer-1&offset=0&limit=50", { token: "token" }));
    expect(screen.getByRole("tab", { name: t("openingDebts.openingDebts") })).toHaveAttribute("aria-selected", "true");
    expect(screen.queryByRole("button", { name: t("openingDebts.reviewCollection") })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole("tab", { name: t("openingDebts.details") }));
    expect(screen.getByDisplayValue(customer.fiscalName)).toBeDisabled();
    expect(screen.queryByRole("button", { name: "Guardar" })).not.toBeInTheDocument();
  });

  it("opens scoped supplier debts from its usual detail window for an administrator", async () => {
    render(<PartyDirectoryPanel app="gestion" kind="suppliers" locale="es" session={{ ...session, permissions: ["ADMIN"] }} allowSafeRetirement />);
    fireEvent.doubleClick((await screen.findByText(supplier.legalName)).closest("[role=row]")!);
    const debtTab = await screen.findByRole("tab", { name: t("openingDebts.openingDebts") });
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.startsWith("/opening-debts"))).toBe(false);
    fireEvent.click(debtTab);
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith("/opening-debts/suppliers?partyId=supplier-1&offset=0&limit=50", { token: "token" }));
    const debtRequests = () => vi.mocked(apiRequest).mock.calls.filter(([path]) => path.startsWith("/opening-debts"));
    expect(debtRequests()).toHaveLength(2);
    fireEvent.click(screen.getByRole("tab", { name: t("openingDebts.details") }));
    fireEvent.click(screen.getByRole("tab", { name: t("openingDebts.openingDebts") }));
    expect(debtRequests()).toHaveLength(2);
  });

  it("does not expose supplier debts through customer collection permission", async () => {
    render(<PartyDirectoryPanel app="gestion" kind="suppliers" locale="es" session={{ ...session, permissions: [...session.permissions, "SUPPLIERS_WRITE"] }} />);
    fireEvent.doubleClick((await screen.findByText(supplier.legalName)).closest("[role=row]")!);
    await screen.findByDisplayValue(supplier.legalName);
    expect(screen.queryByRole("tab", { name: t("openingDebts.openingDebts") })).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.startsWith("/opening-debts"))).toBe(false);
  });

  it("keeps the existing Venta document entry free of the Gestion debt action", async () => {
    render(<PartyDirectoryPanel app="venta" kind="customers" locale="es" session={session} />);
    fireEvent.doubleClick((await screen.findByText(customer.fiscalName)).closest("[role=row]")!);
    await screen.findByRole("dialog", { name: t("customerDocuments.title") });
    expect(screen.queryByRole("button", { name: t("openingDebts.openingDebts") })).not.toBeInTheDocument();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.startsWith("/opening-debts"))).toBe(false);
  });
});

it("preserves a lost-response retry and payment draft when alternating detail and debts tabs", async () => {
  const original = vi.mocked(apiRequest).getMockImplementation()!;
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (path === "/opening-debts/customers?partyId=customer-1&offset=0&limit=50") return [{
      id: "debt-1", partyId: customer.id, partyName: customer.fiscalName, sourceReference: "OPEN-1", supplier: false,
      date: "2025-06-15", status: "PENDIENTE", opening: "12.10", paid: "0.00", outstanding: "12.10", version: 0,
    }];
    if (path === "/opening-debts/customers/payment-methods") return [{ id: "cash", name: "EFECTIVO", active: true, requiresReference: false }];
    if (path.includes("/payments?partyId=")) throw new Error("Lost response");
    return original(path, options);
  });
  render(<PartyDirectoryPanel app="gestion" kind="customers" locale="es" session={{ ...session, permissions: ["ADMIN"] }} allowSafeRetirement />);
  fireEvent.doubleClick((await screen.findByText(customer.fiscalName)).closest("[role=row]")!);
  const documents = await screen.findByRole("dialog", { name: t("customerDocuments.title") });
  fireEvent.click(within(documents).getByRole("button", { name: t("openingDebts.openingDebts") }));
  await screen.findByRole("option", { name: "EFECTIVO" });
  fireEvent.change(screen.getByLabelText(t("openingDebts.debtMethod")), { target: { value: "cash" } });
  fireEvent.change(screen.getByLabelText(t("openingDebts.debtAmount")), { target: { value: "12,10" } });
  fireEvent.click(screen.getByRole("button", { name: t("openingDebts.reviewCollection") }));
  fireEvent.click(screen.getByRole("button", { name: t("openingDebts.confirmCollection") }));
  await screen.findByText(t("openingDebts.debtPaymentError"));
  fireEvent.click(screen.getByRole("tab", { name: t("openingDebts.details") }));
  fireEvent.click(screen.getByRole("tab", { name: t("openingDebts.openingDebts") }));
  expect(screen.getByLabelText(t("openingDebts.debtAmount"))).toHaveValue("12,10");
  fireEvent.click(screen.getByRole("button", { name: t("openingDebts.confirmCollection") }));
  await screen.findByText(t("openingDebts.debtPaymentError"));
  const payments = vi.mocked(apiRequest).mock.calls.filter(([path]) => path.includes("/payments?partyId="));
  expect(payments).toHaveLength(2);
  expect(payments[0][1]?.body).toEqual(payments[1][1]?.body);
  expect(vi.mocked(apiRequest).mock.calls.filter(([path]) => path === "/opening-debts/customers?partyId=customer-1&offset=0&limit=50")).toHaveLength(1);
});
