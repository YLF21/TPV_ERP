// @vitest-environment jsdom

import "@testing-library/jest-dom/vitest";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { TerminalContext, UserSession } from "../types";
import { SalesDocumentScreen } from "./SalesDocumentScreen";

const { apiRequest } = vi.hoisted(() => ({ apiRequest: vi.fn() }));

vi.mock("../api/client", () => ({
  apiRequest,
  apiProblemCode: (error: { problem?: { code?: string } } | null) => error?.problem?.code,
  ApiError: class ApiError extends Error {
    constructor(message: string, readonly status: number) {
      super(message);
    }
  },
}));

const session: UserSession = {
  username: "seller",
  displayName: "Vendedor",
  permissions: ["VENTA"],
  accessToken: "token",
};

const terminalContext: TerminalContext = {
  storeName: "Tienda Principal",
  terminalCode: "01",
};

function directOperation(code: string, permissions: string[] = ["VENTA"]) {
  return {
    code,
    category: "SALE",
    shortcuts: [],
    permissions,
    defaultRequirePermission: false,
    defaultRequirePassword: false,
    requirePermission: false,
    requirePassword: false,
    customized: false,
  };
}

const documentOperationSecurity = {
  storeId: "store-1",
  version: 1,
  operations: [
    "CREATE_PENDING_RECEIVABLE",
    "CREDIT_OVERRIDE",
    "CONFIRM_TRANSFER_PAYMENT",
    "CONFIRM_MANUAL_CARD_PAYMENT",
    "TEMPORARY_NAME",
    "TEMPORARY_PRICE_CHANGE",
    "OPEN_PRICE_PRODUCT",
    "APPLY_SALE_DISCOUNT",
  ].map((code) => directOperation(code)),
};

function configureDocumentApi(
  products: Array<Record<string, unknown>>,
  savedBodies: unknown[] = [],
  operationSecurity = documentOperationSecurity,
  customers: Array<Record<string, unknown>> = [{
    id: "customer-1",
    clientId: "C-001",
    fiscalName: "Cliente Fiscal SL",
    documentNumber: "B11111111",
    paymentTermDays: 30,
  }],
) {
  apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
    if (path.endsWith("/invoice-tax-id")) return Promise.resolve(undefined);
    if (path === "/sales/operation-security") {
      return Promise.resolve(operationSecurity);
    }
    if (path === "/terminal-configuration/payment") {
      return Promise.resolve({
        rules: { cardManualEnabled: true, integratedCardEnabled: false },
        configuration: { provider: "NONE", enabled: false },
      });
    }
    if (path === "/products/sale") return Promise.resolve(products);
    if (path.startsWith("/products/")) {
      const productId = decodeURIComponent(path.slice("/products/".length));
      return Promise.resolve(products.find((product) => product.id === productId));
    }
    if (path.startsWith("/stock?productId=")) return Promise.resolve([]);
    if (path === "/families" || path === "/taxes/selectable") return Promise.resolve([]);
    if (path === "/customers/sale-options") return Promise.resolve(customers);
    if (path === "/warehouses") return Promise.resolve([{
      id: "warehouse-1",
      active: true,
      defaultWarehouse: true,
    }]);
    if (path === "/payment-methods") return Promise.resolve([{
      id: "cash-method",
      name: "EFECTIVO",
      active: true,
    }]);
    if (path === "/pos/sales-document-checkouts/quote") {
      const body = options?.body as {
        lines?: Array<{ cantidad: number; precioUnitario: string; descuento: string }>;
      };
      const total = (body.lines ?? []).reduce((sum, line) => (
        sum + line.cantidad * Number(line.precioUnitario) * (1 - Number(line.descuento) / 100)
      ), 0);
      return Promise.resolve({ total: total.toFixed(2) });
    }
    if (path === "/pos/sale-operation-authorizations/temporary-price") {
      return Promise.resolve({
        token: "temporary-price-proof",
        expiresAt: new Date(Date.now() + 20 * 60_000).toISOString(),
        policyVersion: 1,
      });
    }
    if (path === "/pos/sales-document-checkouts") {
      savedBodies.push(options?.body);
      return Promise.resolve({
        document: { id: "draft-shortcuts" },
        printDocument: null,
      });
    }
    return Promise.reject(new Error(`unexpected request ${path}`));
  });
}

afterEach(() => {
  cleanup();
  localStorage.clear();
  apiRequest.mockReset();
});

describe("SalesDocumentScreen", () => {
  it("only allows customer selection when the seller lacks customer editing permissions", async () => {
    configureDocumentApi([]);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    const selector = within(screen.getByRole("dialog", { name: /seleccionar cliente/i }));
    expect(await selector.findByRole("option", { name: /cliente fiscal sl/i })).toBeVisible();
    expect(selector.queryByRole("button", { name: "Modificar cliente" })).not.toBeInTheDocument();
    fireEvent.keyDown(selector.getByRole("textbox"), { key: "F7" });
    expect(screen.queryByRole("dialog", { name: "Modificar cliente" })).not.toBeInTheDocument();
    expect(selector.getByRole("button", { name: "Seleccionar cliente" })).toBeEnabled();
  });

  it("edits the highlighted customer with F7 and keeps the document customer until selection", async () => {
    const customerA = {
      id: "customer-a", clientId: "C-001", fiscalName: "Cliente Uno SL", documentNumber: "B11111111",
    };
    const customerB = {
      id: "customer-b", clientId: "C-002", fiscalName: "Cliente Dos SL", documentNumber: "12345678Z",
    };
    const address = {
      id: "address-b", address: { address: "CALLE DOS", postalCode: "35120", city: "Mogán", province: "Las Palmas", country: "ES" },
      phone: "600222222", email: null, notes: "",
    };
    const detailedB = {
      ...customerB, documentType: "NIF", active: true, isMember: false, version: 3,
      address: address.address, phone: address.phone, addresses: [address],
      addressBookRevision: 1, addressSyncStatus: "SYNCED",
    };
    configureDocumentApi([], [], documentOperationSecurity, [customerA, customerB]);
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { method?: string; body?: unknown }) => {
      if (path === "/commercial-contact-channels") return Promise.resolve([]);
      if (path === "/customers/customer-b/addresses/refresh") return Promise.resolve(detailedB);
      if (path === "/customers/customer-b" && options?.method === "PUT") {
        return Promise.resolve({ ...detailedB, fiscalName: "Cliente Dos Actualizado SL", version: 4 });
      }
      if (path === "/customers/customer-b") return Promise.resolve(detailedB);
      return respond(path, options);
    });

    render(<SalesDocumentScreen locale="es" session={{ ...session, permissions: ["VENTA", "CUSTOMERS_WRITE"] }}
      terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente uno sl/i }));
    expect(screen.getByRole("button", { name: /cliente uno sl/i })).toBeVisible();

    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    const selector = screen.getByRole("dialog", { name: /seleccionar cliente/i });
    const search = within(selector).getByRole("textbox", { name: "Buscar cliente" });
    fireEvent.change(search, { target: { value: "Dos" } });
    const highlightedB = within(selector).getByRole("option", { name: /cliente dos sl/i });
    expect(highlightedB).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(search, { key: "F7" });

    const editor = await screen.findByRole("dialog", { name: "Modificar cliente" });
    expect(apiRequest).toHaveBeenCalledWith("/customers/customer-b", expect.objectContaining({ token: "token" }));
    await waitFor(() => expect(within(editor).getByRole("button", { name: "Guardar" })).toBeEnabled());
    expect(within(editor).getByLabelText("Nombre o razón social")).toHaveValue("Cliente Dos SL");
    fireEvent.change(within(editor).getByLabelText("Nombre o razón social"), {
      target: { value: "Cliente Dos Actualizado SL" },
    });
    fireEvent.click(within(editor).getByRole("button", { name: "Guardar" }));

    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith("/customers/customer-b", expect.objectContaining({
      method: "PUT", body: expect.objectContaining({ fiscalName: "Cliente Dos Actualizado SL", expectedVersion: 3 }),
    })));
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Modificar cliente" })).not.toBeInTheDocument());
    const reopenedSelector = screen.getByRole("dialog", { name: /seleccionar cliente/i });
    const restoredSearch = within(reopenedSelector).getByRole("textbox", { name: "Buscar cliente" });
    expect(restoredSearch).toHaveValue("Dos");
    expect(restoredSearch).toHaveFocus();
    const updatedB = within(reopenedSelector).getByRole("option", { name: /cliente dos actualizado sl/i });
    expect(updatedB).toHaveAttribute("aria-selected", "true");
    expect(screen.getByRole("button", { name: /cliente uno sl/i })).toBeVisible();
    expect(screen.queryByRole("button", { name: /cliente dos actualizado sl/i })).not.toBeInTheDocument();

    fireEvent.doubleClick(updatedB);
    expect(screen.getByRole("button", { name: /cliente dos actualizado sl/i })).toBeVisible();
  });

  it.each([
    ["INVOICE_PARTY_TAX_ID_REQUIRED", "Completa el NIF del cliente para crear la factura."],
    ["INVOICE_PARTY_TAX_ID_INVALID", "Revisa el NIF del cliente, incluida su letra o dígito de control."],
  ])("checks the selected invoice customer before any line exists: %s", async (code, guidance) => {
    const traceId = "30227772-e393-45ea-be45-b5ebaf540be1";
    configureDocumentApi([], [], documentOperationSecurity, [{
      id: "customer-fiscal",
      clientId: "C-001-000003",
      fiscalName: "Cliente sin NIF válido",
      documentNumber: "",
    }]);
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path === "/pos/sales-document-checkouts/customers/customer-fiscal/invoice-tax-id") {
        return Promise.reject(Object.assign(new Error(`Documento fiscal (Ref: ${traceId})`), {
          problem: { code, traceId },
        }));
      }
      return respond(path, options);
    });

    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente sin nif válido/i }));

    await waitFor(() => expect(apiRequest.mock.calls.some(([path]) =>
      path === "/pos/sales-document-checkouts/customers/customer-fiscal/invoice-tax-id")).toBe(true));
    const customerControl = document.querySelector<HTMLElement>(".sales-document-customer-control")!;
    expect(await within(customerControl).findByRole("alert")).toHaveTextContent(guidance);
    expect(document.body).not.toHaveTextContent(traceId);
    expect(within(customerControl).getByRole("button", { name: "Abrir ficha del cliente" })).toBeVisible();
    expect(within(screen.getByRole("table", { name: "Líneas del documento" })).getAllByRole("row")).toHaveLength(1);
    expect(apiRequest).not.toHaveBeenCalledWith("/pos/sales-document-checkouts/quote", expect.anything());
    expect(apiRequest).not.toHaveBeenCalledWith("/pos/sales-document-checkouts", expect.anything());
  });

  it("leaves a freely selected delivery-note customer without invoice NIF guidance", async () => {
    configureDocumentApi([], [], documentOperationSecurity, [{
      id: "customer-fiscal", clientId: "C-001-000003", fiscalName: "Cliente sin NIF", documentNumber: "",
    }]);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(screen.getByRole("button", { name: "Albarán" }));
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente sin nif/i }));

    expect(screen.getByRole("button", { name: /cliente sin nif/i })).toBeVisible();
    expect(apiRequest.mock.calls.some(([path]) => String(path).includes("/invoice-tax-id"))).toBe(false);
    expect(within(document.querySelector<HTMLElement>(".sales-document-customer-context")!)
      .queryByRole("alert")).not.toBeInTheDocument();
  });

  it("discards an old customer's NIF failure after selecting a different invoice customer", async () => {
    configureDocumentApi([], [], documentOperationSecurity, [
      { id: "customer-1", clientId: "C-001-000003", fiscalName: "Cliente Uno", documentNumber: "" },
      { id: "customer-2", clientId: "C-001-000004", fiscalName: "Cliente Dos", documentNumber: "B11111111" },
    ]);
    let rejectOld!: (reason: unknown) => void;
    const oldCheck = new Promise((_, reject) => { rejectOld = reject; });
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path.endsWith("/customers/customer-1/invoice-tax-id")) return oldCheck;
      if (path.endsWith("/customers/customer-2/invoice-tax-id")) return Promise.resolve(undefined);
      return respond(path, options);
    });

    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente uno/i }));
    await waitFor(() => expect(apiRequest.mock.calls.some(([path]) =>
      path === "/pos/sales-document-checkouts/customers/customer-1/invoice-tax-id")).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente dos/i }));
    await waitFor(() => expect(apiRequest.mock.calls.some(([path]) =>
      path === "/pos/sales-document-checkouts/customers/customer-2/invoice-tax-id")).toBe(true));
    await act(async () => { rejectOld({ problem: { code: "INVOICE_PARTY_TAX_ID_REQUIRED" } }); });

    expect(screen.getByRole("button", { name: /cliente dos/i })).toBeVisible();
    expect(within(document.querySelector<HTMLElement>(".sales-document-customer-context")!)
      .queryByRole("alert")).not.toBeInTheDocument();
  });

  it("rechecks the same customer after correcting their NIF and selecting them again", async () => {
    configureDocumentApi([], [], documentOperationSecurity, [{
      id: "customer-fiscal", clientId: "C-001-000003", fiscalName: "Cliente Corregido", documentNumber: "",
    }]);
    let checkCount = 0;
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path === "/pos/sales-document-checkouts/customers/customer-fiscal/invoice-tax-id") {
        checkCount += 1;
        return checkCount === 1
          ? Promise.reject({ problem: { code: "INVOICE_PARTY_TAX_ID_REQUIRED" } })
          : Promise.resolve(undefined);
      }
      return respond(path, options);
    });

    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente corregido/i }));
    const customerControl = document.querySelector<HTMLElement>(".sales-document-customer-control")!;
    expect(await within(customerControl).findByRole("alert")).toHaveTextContent("Completa el NIF");

    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente corregido/i }));
    await waitFor(() => expect(checkCount).toBe(2));
    await waitFor(() => expect(within(customerControl).queryByRole("alert")).not.toBeInTheDocument());
  });

  it("shows a fiscal rejection returned by quote after the customer's NIF check succeeded", async () => {
    configureDocumentApi([{
      id: "product-1", code: "P-001", name: "Producto fiscal", salePrice: 10,
      active: true, taxesIncluded: true, taxRegime: "IVA", taxPercentage: 21,
    }]);
    let rejectQuote!: (reason: unknown) => void;
    const pendingQuote = new Promise((_, reject) => { rejectQuote = reject; });
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path === "/pos/sales-document-checkouts/quote") return pendingQuote;
      return respond(path, options);
    });

    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", { name: /seleccionar cliente/i }))
      .getByRole("option", { name: /cliente fiscal sl/i }));
    await waitFor(() => expect(apiRequest.mock.calls.some(([path]) =>
      path === "/pos/sales-document-checkouts/customers/customer-1/invoice-tax-id")).toBe(true));
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);
    await waitFor(() => expect(apiRequest.mock.calls.some(([path]) =>
      path === "/pos/sales-document-checkouts/quote")).toBe(true));
    await act(async () => { rejectQuote({ problem: { code: "INVOICE_PARTY_TAX_ID_INVALID" } }); });

    const customerControl = document.querySelector<HTMLElement>(".sales-document-customer-control")!;
    expect(await within(customerControl).findByRole("alert"))
      .toHaveTextContent("Revisa el NIF del cliente, incluida su letra o dígito de control.");
    expect(within(customerControl).getByRole("button", { name: "Abrir ficha del cliente" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Guardar borrador" })).toBeDisabled();
    expect(apiRequest.mock.calls.some(([path]) => path === "/pos/sales-document-checkouts")).toBe(false);
  });

  it("moves across document lines for every repeated arrow and ignores repeated commands", async () => {
    configureDocumentApi(["uno", "dos", "tres"].map((name, index) => ({
      id: `product-${index + 1}`,
      code: `P-00${index + 1}`,
      name: `Producto ${name}`,
      salePrice: 5,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    })));
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    const quickEntry = await screen.findByLabelText(/entrada.*c.digo/i);
    await waitFor(() => expect(quickEntry).toBeEnabled());
    for (const code of ["P-001", "P-002", "P-003"]) {
      fireEvent.change(quickEntry, { target: { value: code } });
      fireEvent.submit(quickEntry.closest("form")!);
    }
    const first = screen.getByText("Producto uno").closest("tr")!;
    const second = screen.getByText("Producto dos").closest("tr")!;
    const last = screen.getByText("Producto tres").closest("tr")!;
    expect(last).toHaveClass("selected");
    const linesViewport = document.querySelector<HTMLElement>(".sales-document-lines")!;
    linesViewport.scrollTop = 100;
    Object.defineProperties(linesViewport, {
      clientHeight: { configurable: true, value: 100 },
      scrollHeight: { configurable: true, value: 500 },
    });
    vi.spyOn(linesViewport, "getBoundingClientRect").mockReturnValue({ top: 0, bottom: 100 } as DOMRect);
    vi.spyOn(first, "getBoundingClientRect").mockReturnValue({ top: -20, bottom: 0 } as DOMRect);

    vi.useFakeTimers();
    try {
      fireEvent.keyDown(window, { key: "ArrowUp" });
      expect(second).toHaveClass("selected");
      fireEvent.keyDown(window, { key: "ArrowUp", repeat: true });
      act(() => vi.advanceTimersByTime(179));
      expect(second).toHaveClass("selected");
      act(() => vi.advanceTimersByTime(1));
      expect(first).toHaveClass("selected");
      expect(linesViewport.scrollTop).toBe(80);
      act(() => vi.advanceTimersByTime(70));
      expect(first).toHaveClass("selected");
      fireEvent.keyUp(window, { key: "ArrowUp" });
      fireEvent.keyDown(window, { key: "ArrowDown" });
      expect(second).toHaveClass("selected");
      act(() => vi.advanceTimersByTime(180));
      expect(last).toHaveClass("selected");
      fireEvent.keyUp(window, { key: "ArrowDown" });
      act(() => vi.advanceTimersByTime(500));
      expect(last).toHaveClass("selected");
    } finally {
      vi.useRealTimers();
    }

    fireEvent.keyDown(window, { key: "End", repeat: true });
    fireEvent.keyDown(window, { key: "PageDown", repeat: true });
    fireEvent.keyDown(window, { key: "+", code: "NumpadAdd", ctrlKey: true, repeat: true });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(within(last).getByText("1")).toBeInTheDocument();
  });

  it("shows the actual SaaS store code in its own footer and omits invalid values", () => {
    configureDocumentApi([]);
    const view = render(<SalesDocumentScreen locale="es" session={session}
      terminalContext={{ ...terminalContext, companyName: "Mi Empresa", terminalName: "Caja Principal", storeInternalCode: "3500002" }} />);
    const topbar = document.querySelector(".sales-document-topbar") as HTMLElement;
    expect(topbar).toHaveTextContent("Mi Empresa");
    expect(topbar).not.toHaveTextContent("Caja Principal");
    expect(topbar).not.toHaveTextContent("Tienda Principal");
    expect(screen.getByText("Tienda Principal · 3500002")).toHaveAttribute("title", "Código de tienda en el servidor central");
    view.rerender(<SalesDocumentScreen locale="es" session={session}
      terminalContext={{ ...terminalContext, storeInternalCode: "0000000" }} />);
    expect(topbar.querySelector(".desktop-header-context")).toHaveTextContent(/^—$/);
    expect(screen.getByText("Tienda Principal")).not.toHaveAttribute("title");
  });

  it("opens product search by touch and types into the contextual customer keyboard", async () => {
    configureDocumentApi([]);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} interfaceMode="TOUCH" />);
    const quickEntry = await screen.findByLabelText(/entrada.*c.digo/i);
    await waitFor(() => expect(quickEntry).toBeEnabled());
    expect(screen.queryByRole("group", { name: "Teclado alfanumérico" })).not.toBeInTheDocument();
    fireEvent.click(quickEntry);
    const productDialog = screen.getByRole("dialog", { name: /buscador de productos/i });
    const productKeyboard = within(productDialog).getByRole("group", { name: "Teclado alfanumérico" });
    fireEvent.click(within(productKeyboard).getByRole("button", { name: "P" }));
    expect(within(productDialog).getByRole("combobox")).toHaveValue("P");
    fireEvent.click(within(productDialog).getByRole("button", { name: "Cerrar" }));
    await waitFor(() => expect(quickEntry).toHaveFocus());
    fireEvent.keyDown(window, { key: "End" });
    const customerDialog = screen.getByRole("dialog", { name: /seleccionar cliente/i });
    const customerInput = within(customerDialog).getByRole("textbox", { name: "Buscar cliente" });
    fireEvent.focus(customerInput);
    const customerKeyboard = await within(customerDialog).findByRole("group", { name: "Teclado alfanumérico" });
    fireEvent.click(within(customerKeyboard).getByRole("button", { name: "C" }));
    expect(customerInput).toHaveValue("C");
  });

  it("starts blank, quotes authoritatively and saves an independent invoice draft", async () => {
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path.endsWith("/invoice-tax-id")) return Promise.resolve(undefined);
      if (path === "/products/sale") return Promise.resolve([{
        id: "product-1",
        code: "P-001",
        barcode: "840000000001",
        name: "Producto fiscal",
        salePrice: 10,
        active: true,
        taxesIncluded: true,
        taxRegime: "IVA",
        taxPercentage: 21,
      }]);
      if (path === "/customers/sale-options") return Promise.resolve([{
        id: "customer-1",
        clientId: "C-001",
        fiscalName: "Cliente Fiscal SL",
        documentNumber: "B11111111",
        addresses: [
          { id: "default-contact", address: { address: "CALLE PRINCIPAL", city: "MOGÁN", country: "ES" } },
          { id: "chosen-contact", address: { address: "CALLE SECUNDARIA", city: "MADRID", country: "ES" } },
        ],
      }]);
      if (path === "/warehouses") return Promise.resolve([{
        id: "warehouse-1",
        active: true,
        defaultWarehouse: true,
      }]);
      if (path === "/pos/sales-document-checkouts/quote") {
        expect(options?.body).toMatchObject({
          type: "FACTURA_VENTA",
          customerId: "customer-1",
          customerAddressId: "chosen-contact",
          wholesaleMode: true,
          completionMode: "DRAFT",
          payments: [],
        });
        return Promise.resolve({ total: "10.00" });
      }
      if (path === "/pos/sales-document-checkouts") {
        expect(options?.body).toMatchObject({
          type: "FACTURA_VENTA",
          customerId: "customer-1",
          customerAddressId: "chosen-contact",
          warehouseId: "warehouse-1",
          wholesaleMode: true,
          completionMode: "DRAFT",
          quotedTotal: "10.00",
          payments: [],
        });
        return Promise.resolve({ document: { id: "draft-1" }, printDocument: null });
      }
      return Promise.reject(new Error(`unexpected request ${path}`));
    });

    render(
      <SalesDocumentScreen
        locale="es"
        session={session}
        terminalContext={terminalContext}
      />,
    );

    const topbar = document.querySelector<HTMLElement>(".sales-document-topbar")!;
    expect(within(topbar).getByRole("img", { name: "esPOS" }).parentElement)
      .toHaveClass("sales-document-app-badge");
    expect(within(topbar).getByRole("heading", { name: "Venta documental" })).toBeVisible();
    expect(within(topbar).getByRole("button", { name: "Factura" })).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    expect(within(screen.getByRole("table", { name: "Líneas del documento" }))
      .getAllByRole("row")).toHaveLength(1);
    fireEvent.keyDown(window, { key: "m", ctrlKey: true });
    expect(await screen.findByText("Modo MAYORISTA activado")).toBeVisible();
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    const customerDialog = screen.getByRole("dialog", { name: /seleccionar cliente/i });
    fireEvent.doubleClick(within(customerDialog).getByRole("option", {
      name: /cliente fiscal sl/i,
    }));
    const addressDialog = screen.getByRole("dialog", { name: "Seleccionar dirección" });
    fireEvent.doubleClick(within(addressDialog).getByText("CALLE SECUNDARIA").closest("tr")!);

    const quickEntry = screen.getByLabelText(/entrada rápida/i);
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);

    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      "/pos/sales-document-checkouts/quote",
      expect.any(Object),
    ));
    await waitFor(() => expect(
      screen.getByRole("button", { name: "Guardar borrador" }),
    ).toBeEnabled());
    const finalActions = document.querySelector<HTMLElement>(".sales-document-final-actions")!;
    expect(within(finalActions).getAllByRole("button")).toHaveLength(2);
    expect(within(finalActions).queryByRole("button", { name: /pendiente de pago/i }))
      .not.toBeInTheDocument();
    expect(within(finalActions).getByRole("button", { name: /confirmar y cobrar/i }))
      .toBeEnabled();

    fireEvent.click(screen.getByRole("button", { name: "Guardar borrador" }));

    expect(await screen.findByText("Borrador guardado")).toBeInTheDocument();
    expect(within(screen.getByRole("table", { name: "Líneas del documento" }))
      .getAllByRole("row")).toHaveLength(1);
  });

  it("opens the full product finder when the quick code is unknown", async () => {
    apiRequest.mockImplementation((path: string) => {
      if (path === "/products/sale") return Promise.resolve([{
        id: "product-1",
        code: "P-001",
        name: "Café molido",
        salePrice: 10,
        active: true,
      }]);
      if (path === "/customers/sale-options") return Promise.resolve([]);
      if (path === "/warehouses") return Promise.resolve([{ id: "warehouse-1", active: true }]);
      return Promise.reject(new Error(`unexpected request ${path}`));
    });

    render(
      <SalesDocumentScreen
        locale="es"
        session={session}
        terminalContext={terminalContext}
      />,
    );

    const quickEntry = await screen.findByLabelText(/entrada rápida/i);
    fireEvent.change(quickEntry, { target: { value: "Café" } });
    fireEvent.submit(quickEntry.closest("form")!);

    expect(screen.getByRole("dialog", { name: /buscador de productos/i })).toBeInTheDocument();
  });

  it("imports a persisted draft with the keyboard and updates the same document", async () => {
    const updatedBodies: unknown[] = [];
    apiRequest.mockImplementation((path: string, options?: { method?: string; body?: unknown }) => {
      if (path.endsWith("/invoice-tax-id")) return Promise.resolve(undefined);
      if (path === "/sales/operation-security") {
        return Promise.resolve(documentOperationSecurity);
      }
      if (path === "/terminal-configuration/payment") {
        return Promise.resolve({
          rules: { cardManualEnabled: true, integratedCardEnabled: false },
          configuration: { provider: "NONE", enabled: false },
        });
      }
      if (path === "/products/sale") return Promise.resolve([{
        id: "product-1",
        code: "P-001",
        barcode: "840000000001",
        name: "Producto fiscal",
        salePrice: 20,
        wholesalePrice: 12,
        active: true,
        taxesIncluded: true,
        taxRegime: "IVA",
        taxPercentage: 21,
      }]);
      if (path === "/customers/sale-options") return Promise.resolve([{
        id: "customer-2",
        clientId: "C-002",
        fiscalName: "Cliente Borrador SL",
        documentNumber: "B22222222",
        paymentTermDays: 30,
      }]);
      if (path === "/warehouses") return Promise.resolve([{
        id: "warehouse-1",
        active: true,
        defaultWarehouse: true,
      }]);
      if (path === "/pos/sales-document-drafts") return Promise.resolve([{
        id: "draft-1",
        version: 2,
        type: "ALBARAN_VENTA",
        date: "2026-08-10",
        customerId: "customer-1",
        customerName: "Cliente anterior",
        total: "5.00",
        createdAt: "2026-08-10T09:00:00Z",
      }, {
        id: "draft-2",
        version: 7,
        type: "FACTURA_VENTA",
        date: "2026-08-11",
        customerId: "customer-2",
        customerName: "Cliente Borrador SL",
        total: "19.00",
        createdAt: "2026-08-11T10:00:00Z",
      }]);
      if (path === "/pos/sales-document-drafts/draft-2" && options?.method === "PUT") {
        updatedBodies.push(options.body);
        return Promise.resolve({ document: { id: "draft-2" }, printDocument: null });
      }
      if (path === "/pos/sales-document-drafts/draft-2") return Promise.resolve({
        id: "draft-2",
        version: 7,
        type: "FACTURA_VENTA",
        date: "2026-08-11",
        dueDate: "2026-09-10",
        warehouseId: "warehouse-1",
        customerId: "customer-2",
        customerAddressId: "stored-contact",
        customerContactSnapshot: { id: "stored-contact", address: { address: "CALLE HISTÓRICA", country: "ES" }, phone: "600111222" },
        customerName: "Cliente Borrador SL",
        globalDiscount: "5.00",
        documentDiscountPercent: "5.00",
        wholesaleMode: true,
        total: "19.00",
        internalComment: "Conservar observación interna",
        createdAt: "2026-08-11T10:00:00Z",
        lines: [{
          id: "line-2",
          productId: "product-1",
          position: 1,
          quantity: "1",
          code: "P-001",
          barcode: "840000000001",
          name: "Producto fiscal",
          rate: "TARIFA-MAYORISTA",
          unitPrice: "12.00",
          discount: "0.00",
          taxesIncluded: true,
          taxRegime: "IVA",
          taxPercentage: "21.00",
          serialNumbers: [],
          temporaryNameOverride: false,
          temporaryPriceOverride: false,
        }],
      });
      if (path === "/pos/sales-document-drafts/draft-2/quote") {
        expect(options?.body).toMatchObject({
          customerAddressId: "stored-contact",
          draftVersion: 7,
          globalDiscount: "0.00",
          documentDiscountPercent: "5.00",
          internalComment: "Conservar observación interna",
          wholesaleMode: true,
          lines: [{
            cartLineId: "line-2",
            precioUnitario: "12.00",
            tarifa: "TARIFA-MAYORISTA",
          }],
        });
        return Promise.resolve({ total: "19.00" });
      }
      return Promise.reject(new Error(`unexpected request ${path}`));
    });

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    fireEvent.click(await screen.findByRole("button", { name: "Importar borrador" }));
    const dialog = await screen.findByRole("dialog", { name: "Importar borrador" });
    const searchInput = within(dialog).getByRole("textbox", { name: "Buscar borrador" });
    const options = await within(dialog).findAllByRole("option");
    expect(options[0]).toHaveAttribute("aria-selected", "true");
    expect(within(dialog).queryByText("draft-1")).not.toBeInTheDocument();
    expect(within(dialog).queryByText("draft-2")).not.toBeInTheDocument();

    fireEvent.keyDown(searchInput, { key: "ArrowDown" });
    expect(options[1]).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(searchInput, { key: "Enter" });

    expect(await screen.findByText("Borrador importado")).toBeInTheDocument();
    expect(screen.queryByRole("dialog", { name: "Importar borrador" }))
      .not.toBeInTheDocument();
    expect(screen.getByText("Producto fiscal")).toBeVisible();
    expect(screen.getByRole("button", { name: /cliente borrador sl/i })).toBeVisible();
    fireEvent.keyDown(window, { key: "m", ctrlKey: true });
    expect(await screen.findByText("Ctrl+M solo puede cambiar el modo con el carrito vacío"))
      .toBeVisible();
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      "/pos/sales-document-drafts/draft-2/quote",
      expect.any(Object),
    ));

    const save = screen.getByRole("button", { name: "Guardar borrador" });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);

    await waitFor(() => expect(updatedBodies).toHaveLength(1));
    expect(updatedBodies[0]).toMatchObject({
      customerAddressId: "stored-contact",
      draftVersion: 7,
      date: "2026-08-11",
      dueDate: "2026-09-10",
      globalDiscount: "0.00",
      documentDiscountPercent: "5.00",
      internalComment: "Conservar observación interna",
      wholesaleMode: true,
      completionMode: "DRAFT",
      lines: [{
        productoId: "product-1",
        cartLineId: "line-2",
      }],
    });
    expect(await screen.findByText("Borrador guardado")).toBeInTheDocument();
  });

  it.each([
    { label: "false", wholesaleMode: false },
    { label: "absent", wholesaleMode: undefined },
  ])("keeps normal pricing when a persisted draft wholesale mode is $label", async ({ wholesaleMode }) => {
    const updatedBodies: unknown[] = [];
    apiRequest.mockImplementation((path: string, options?: { method?: string; body?: unknown }) => {
      if (path.endsWith("/invoice-tax-id")) return Promise.resolve(undefined);
      if (path === "/sales/operation-security") return Promise.resolve(documentOperationSecurity);
      if (path === "/terminal-configuration/payment") {
        return Promise.resolve({
          rules: { cardManualEnabled: true, integratedCardEnabled: false },
          configuration: { provider: "NONE", enabled: false },
        });
      }
      if (path === "/products/sale") return Promise.resolve([{
        id: "product-1",
        code: "P-001",
        name: "Producto fiscal",
        salePrice: 20,
        wholesalePrice: 12,
        active: true,
        taxesIncluded: true,
        taxRegime: "IVA",
        taxPercentage: 21,
      }]);
      if (path === "/customers/sale-options") return Promise.resolve([{
        id: "customer-1",
        clientId: "C-001",
        fiscalName: "Cliente Borrador SL",
        documentNumber: "B22222222",
        paymentTermDays: 30,
      }]);
      if (path === "/warehouses") return Promise.resolve([{
        id: "warehouse-1",
        active: true,
        defaultWarehouse: true,
      }]);
      if (path === "/pos/sales-document-drafts") return Promise.resolve([{
        id: "draft-normal",
        version: 3,
        type: "FACTURA_VENTA",
        date: "2026-08-11",
        customerId: "customer-1",
        customerName: "Cliente Borrador SL",
        total: "20.00",
        createdAt: "2026-08-11T10:00:00Z",
      }]);
      if (path === "/pos/sales-document-drafts/draft-normal" && options?.method === "PUT") {
        updatedBodies.push(options.body);
        return Promise.resolve({ document: { id: "draft-normal" }, printDocument: null });
      }
      if (path === "/pos/sales-document-drafts/draft-normal") return Promise.resolve({
        id: "draft-normal",
        version: 3,
        type: "FACTURA_VENTA",
        date: "2026-08-11",
        dueDate: "2026-09-10",
        warehouseId: "warehouse-1",
        customerId: "customer-1",
        customerName: "Cliente Borrador SL",
        globalDiscount: "0.00",
        total: "20.00",
        createdAt: "2026-08-11T10:00:00Z",
        ...(wholesaleMode === undefined ? {} : { wholesaleMode }),
        lines: [{
          id: "line-normal",
          productId: "product-1",
          position: 1,
          quantity: "1",
          code: "P-001",
          name: "Producto fiscal",
          rate: "TARIFA-MAYORISTA",
          unitPrice: "20.00",
          discount: "0.00",
          taxesIncluded: true,
          taxRegime: "IVA",
          taxPercentage: "21.00",
          serialNumbers: [],
          temporaryNameOverride: false,
          temporaryPriceOverride: false,
        }],
      });
      if (path === "/pos/sales-document-drafts/draft-normal/quote") {
        expect(options?.body).toHaveProperty("wholesaleMode", false);
        expect(options?.body).toMatchObject({
          lines: [{
            cartLineId: "line-normal",
            precioUnitario: "20.00",
            tarifa: "TARIFA-MAYORISTA",
          }],
        });
        return Promise.resolve({ total: "20.00" });
      }
      return Promise.reject(new Error(`unexpected request ${path}`));
    });

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    fireEvent.click(await screen.findByRole("button", { name: "Importar borrador" }));
    const dialog = await screen.findByRole("dialog", { name: "Importar borrador" });
    await within(dialog).findByRole("option", { name: /Cliente Borrador SL/, selected: true });
    fireEvent.keyDown(within(dialog).getByRole("textbox", { name: "Buscar borrador" }), {
      key: "Enter",
    });

    expect(await screen.findByText("Borrador importado")).toBeInTheDocument();
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      "/pos/sales-document-drafts/draft-normal/quote",
      expect.any(Object),
    ));
    const save = screen.getByRole("button", { name: "Guardar borrador" });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);
    await waitFor(() => expect(updatedBodies).toHaveLength(1));
    expect(updatedBodies[0]).toHaveProperty("wholesaleMode", false);
    expect(updatedBodies[0]).toMatchObject({
      lines: [{
        cartLineId: "line-normal",
        precioUnitario: "20.00",
        tarifa: "TARIFA-MAYORISTA",
      }],
    });
  });

  it("starts checkout with a new id after a draft save response is lost", async () => {
    const draftSaveBodies: Array<{ checkoutId: string }> = [];
    const checkoutBodies: Array<{ checkoutId: string; completionMode: string }> = [];
    apiRequest.mockImplementation((path: string, options?: {
      method?: string;
      body?: unknown;
    }) => {
      if (path.endsWith("/invoice-tax-id")) return Promise.resolve(undefined);
      if (path === "/sales/operation-security") {
        return Promise.resolve(documentOperationSecurity);
      }
      if (path === "/terminal-configuration/payment") {
        return Promise.resolve({
          rules: { cardManualEnabled: true, integratedCardEnabled: false },
          configuration: { provider: "NONE", enabled: false },
        });
      }
      if (path === "/products/sale") return Promise.resolve([{
        id: "product-1",
        code: "P-001",
        name: "Producto fiscal",
        salePrice: 22.10,
        active: true,
        taxesIncluded: true,
        taxRegime: "IVA",
        taxPercentage: 21,
      }]);
      if (path === "/customers/sale-options") return Promise.resolve([{
        id: "customer-1",
        clientId: "C-001",
        fiscalName: "Cliente Fiscal SL",
        documentNumber: "B11111111",
        paymentTermDays: 30,
      }]);
      if (path === "/warehouses") return Promise.resolve([{
        id: "warehouse-1",
        active: true,
        defaultWarehouse: true,
      }]);
      if (path === "/payment-methods") return Promise.resolve([{
        id: "cash-method",
        name: "EFECTIVO",
        active: true,
      }]);
      if (path.endsWith("/quote")) {
        return Promise.resolve({
          total: "22.10",
          credit: {
            enabled: true,
            blocked: false,
            outstandingDebt: "0.00",
            overdueDebt: "0.00",
            limit: null,
            availableCredit: null,
          },
        });
      }
      if (path === "/pos/sales-document-checkouts" && options?.method !== "PUT") {
        const body = options?.body as { checkoutId: string; completionMode: string };
        if (body.completionMode === "DRAFT") {
          draftSaveBodies.push(body);
          return Promise.reject(new Error("Respuesta del guardado perdida"));
        }
        checkoutBodies.push(body);
        return Promise.resolve({
          document: { id: "invoice-1", numero: "FV-001-26-000001" },
          printDocument: null,
        });
      }
      return Promise.reject(new Error(`unexpected request ${path}`));
    });

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    fireEvent.keyDown(window, { key: "m", ctrlKey: true });
    fireEvent.click(await screen.findByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", {
      name: /seleccionar cliente/i,
    })).getByRole("option", { name: /cliente fiscal sl/i }));
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);

    const save = screen.getByRole("button", { name: "Guardar borrador" });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);
    expect(await screen.findByText("Respuesta del guardado perdida")).toBeVisible();
    expect(draftSaveBodies).toHaveLength(1);

    fireEvent.click(screen.getByRole("button", { name: /confirmar y cobrar/i }));
    const payment = await screen.findByRole("dialog", { name: "COBRO" });
    await waitFor(() => expect(within(payment).getByRole("button", {
      name: "ACEPTAR",
    })).toBeEnabled());
    fireEvent.keyDown(window, { key: "F8" });
    await waitFor(() => expect(within(payment).getByRole("button", {
      name: /pendiente/i,
    })).toHaveClass("selected"));
    fireEvent.click(within(payment).getByRole("button", { name: "ACEPTAR" }));

    await waitFor(() => expect(checkoutBodies).toHaveLength(1));
    expect(checkoutBodies[0]).toMatchObject({
      completionMode: "CONFIRM_PENDING",
      wholesaleMode: true,
    });
    expect(checkoutBodies[0].checkoutId).not.toBe(draftSaveBodies[0].checkoutId);
  });

  it.each(["Factura", "Albarán"])("keeps %s editable and payable after cancelling checkout", async (documentType) => {
    const savedBodies: unknown[] = [];
    configureDocumentApi([{
      id: "product-1",
      code: "P-001",
      name: "Producto fiscal",
      salePrice: 10,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }], savedBodies);

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    fireEvent.click(screen.getByRole("button", { name: documentType }));
    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(await within(screen.getByRole("dialog", {
      name: /seleccionar cliente/i,
    })).findByRole("option", { name: /cliente fiscal sl/i }));
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);

    const confirm = screen.getByRole("button", { name: /confirmar y cobrar/i });
    await waitFor(() => expect(confirm).toBeEnabled());
    fireEvent.click(confirm);
    const payment = await screen.findByRole("dialog", { name: "COBRO" });
    await waitFor(() => expect(within(payment).getByRole("button", {
      name: "ACEPTAR",
    })).toBeEnabled());
    fireEvent.keyDown(window, { key: "Escape" });

    await waitFor(() => expect(screen.queryByRole("dialog", { name: "COBRO" })).not.toBeInTheDocument());
    expect(screen.getByRole("table", { name: "Líneas del documento" })).toHaveTextContent("Producto fiscal");
    expect(screen.getByRole("button", { name: /cliente fiscal sl/i })).toBeVisible();
    await waitFor(() => expect(screen.getByRole("button", { name: "Guardar borrador" })).toBeEnabled());
    expect(confirm).toBeEnabled();
    expect(savedBodies).toHaveLength(0);

    fireEvent.click(confirm);
    const reopenedPayment = await screen.findByRole("dialog", { name: "COBRO" });
    await waitFor(() => expect(within(reopenedPayment).getByRole("button", {
      name: "ACEPTAR",
    })).toBeEnabled());
  });

  it.each(["success", "failure"])("locks document edits until a slow draft save returns %s", async (outcome) => {
    const savedBodies: unknown[] = [];
    configureDocumentApi([{
      id: "product-1", code: "P-001", name: "Producto fiscal", salePrice: 10, active: true,
      taxesIncluded: true, taxRegime: "IVA", taxPercentage: 21,
    }, {
      id: "product-2", code: "P-002", name: "Producto adicional", salePrice: 5, active: true,
      taxesIncluded: true, taxRegime: "IVA", taxPercentage: 21,
    }]);
    let finishSave!: () => void;
    const saveResponse = new Promise((resolve, reject) => {
      finishSave = () => outcome === "success"
        ? resolve({ document: { id: "draft-1" } })
        : reject(new Error("No se pudo guardar el borrador"));
    });
    const respond = apiRequest.getMockImplementation()!;
    apiRequest.mockImplementation((path: string, options?: { body?: unknown }) => {
      if (path === "/pos/sales-document-checkouts") {
        savedBodies.push(options?.body);
        return saveResponse;
      }
      return respond(path, options);
    });

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
      interfaceMode="TOUCH"
    />);
    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(await within(screen.getByRole("dialog", {
      name: /seleccionar cliente/i,
    })).findByRole("option", { name: /cliente fiscal sl/i }));
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);
    fireEvent.click(screen.getByRole("button", { name: "Cantidad +1" }));
    const save = screen.getByRole("button", { name: "Guardar borrador" });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.change(quickEntry, { target: { value: "P-002" } });
    fireEvent.click(save);
    expect(savedBodies).toHaveLength(1);
    expect(savedBodies[0]).toMatchObject({ lines: [{ productoId: "product-1", cantidad: 2 }] });

    fireEvent.submit(quickEntry.closest("form")!);
    expect(screen.queryByText("Producto adicional")).not.toBeInTheDocument();
    expect(quickEntry).toBeDisabled();
    expect(within(quickEntry.closest("form")!).getByRole("button")).toBeDisabled();
    expect(screen.getByRole("button", { name: /cliente fiscal sl/i })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Factura" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Albarán" })).toBeDisabled();
    for (const name of ["Cantidad +1", "Cantidad -1"]) {
      const quantityButton = screen.getByRole("button", { name });
      expect(quantityButton).toBeDisabled();
      fireEvent.click(quantityButton);
      expect(within(screen.getByText("Producto fiscal").closest("tr")!).getByText("2")).toBeVisible();
    }
    fireEvent.keyDown(window, { key: "x" });
    expect(quickEntry).toHaveValue("P-002");

    finishSave();
    await waitFor(() => expect(quickEntry).toBeEnabled());
    expect(screen.getByRole("button", { name: "Albarán" })).toBeEnabled();
    if (outcome === "success") {
      expect(screen.queryByText("Producto fiscal")).not.toBeInTheDocument();
    } else {
      expect(screen.getByText("No se pudo guardar el borrador")).toBeVisible();
      expect(save).toBeEnabled();
      fireEvent.submit(quickEntry.closest("form")!);
      expect(screen.getByText("Producto adicional")).toBeVisible();
    }
  });

  it.each([
    ["1.", "1.00"], ["1.5", "1.50"], ["1,", "1.00"], ["1,50", "1.50"],
  ])("adds product code zero at the quick price %s", async (input, expectedPrice) => {
    const savedBodies: unknown[] = [];
    configureDocumentApi([{
      id: "product-zero", code: "0", name: "Artículo libre", salePrice: 0,
      active: true, taxesIncluded: true, taxRegime: "IVA", taxPercentage: 21,
    }], savedBodies);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    await waitFor(() => expect(quickEntry).toBeEnabled());
    fireEvent.click(screen.getByRole("button", { name: /seleccionar cliente/i }));
    fireEvent.doubleClick(within(screen.getByRole("dialog", {
      name: /seleccionar cliente/i,
    })).getByRole("option", { name: /cliente fiscal sl/i }));
    fireEvent.change(quickEntry, { target: { value: "2" } });
    fireEvent.keyDown(quickEntry, { key: "*", code: "Digit8" });
    fireEvent.change(quickEntry, { target: { value: input } });
    fireEvent.submit(quickEntry.closest("form")!);

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(screen.getByText("Artículo libre")).toBeVisible();
    expect(quickEntry).toHaveValue("");
    expect(screen.getByText(/^Cantidad: 1$/)).toBeVisible();
    const save = screen.getByRole("button", { name: "Guardar borrador" });
    await waitFor(() => expect(save).toBeEnabled());
    fireEvent.click(save);
    await waitFor(() => expect(savedBodies).toHaveLength(1));
    expect(savedBodies[0]).toMatchObject({
      lines: [{ productoId: "product-zero", cantidad: 2, precioUnitario: expectedPrice,
        temporaryPriceOverride: false }],
      quotedTotal: (2 * Number(expectedPrice)).toFixed(2),
    });
  });

  it("keeps exact decimal product identifiers ahead of quick prices", async () => {
    configureDocumentApi([
      { id: "product-zero", code: "0", name: "Artículo libre", salePrice: 0, active: true },
      { id: "product-code", code: "1.5", name: "Código decimal", salePrice: 9, active: true },
      { id: "product-barcode", code: "P-2", barcode: "2.5", name: "Barras decimal", salePrice: 8, active: true },
    ]);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    await waitFor(() => expect(quickEntry).toBeEnabled());
    for (const value of ["1.5", "2.5"]) {
      fireEvent.change(quickEntry, { target: { value } });
      fireEvent.submit(quickEntry.closest("form")!);
    }
    expect(screen.getByText("Código decimal")).toBeVisible();
    expect(screen.getByText("Barras decimal")).toBeVisible();
    expect(screen.queryByText("Artículo libre")).not.toBeInTheDocument();
  });

  it.each([
    { product: null, input: "1.5", error: "No está configurado el producto con código 0" },
    { product: { active: false }, input: "1.5", error: "El producto con código 0 no está activo" },
    { product: { active: true }, input: "0.", error: "Introduce un precio mayor que 0" },
  ])("rejects an unavailable product zero or invalid quick price: $error", async ({ product, input, error }) => {
    configureDocumentApi(product ? [{
      id: "product-zero", code: "0", name: "Artículo libre", salePrice: 0, ...product,
    }] : []);
    render(<SalesDocumentScreen locale="es" session={session} terminalContext={terminalContext} />);
    const quickEntry = screen.getByLabelText(/entrada.*c.digo/i);
    await waitFor(() => expect(quickEntry).toBeEnabled());
    fireEvent.change(quickEntry, { target: { value: input } });
    fireEvent.submit(quickEntry.closest("form")!);
    expect(screen.getByRole("alert")).toHaveTextContent(error);
    expect(screen.queryByText("Artículo libre")).not.toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("sorts, reorders, resizes and aligns the document line columns", async () => {
    configureDocumentApi([{
      id: "product-z",
      code: "P-002",
      name: "Producto zeta",
      salePrice: 2,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }, {
      id: "product-a",
      code: "P-001",
      name: "Producto alfa",
      salePrice: 1,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }]);

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    const quickEntry = await screen.findByLabelText(/entrada.*c.digo/i);
    for (const code of ["P-002", "P-001"]) {
      fireEvent.change(quickEntry, { target: { value: code } });
      fireEvent.submit(quickEntry.closest("form")!);
    }

    const table = screen.getByRole("table", { name: /l.neas del documento/i });
    const lineRows = () => Array.from(
      table.querySelectorAll<HTMLTableRowElement>("tbody tr[data-sales-document-line-id]"),
    );
    expect(lineRows()[0]).toHaveTextContent("Producto zeta");
    expect(lineRows()[1]).toHaveTextContent("Producto alfa");

    fireEvent.click(within(table).getByRole("button", { name: "Ordenar por Nombre" }));
    expect(lineRows()[0]).toHaveTextContent("Producto alfa");
    expect(lineRows()[1]).toHaveTextContent("Producto zeta");

    const quantityHeader = within(table).getByRole("columnheader", { name: /cantidad/i });
    fireEvent.keyDown(quantityHeader, { key: "ArrowLeft", ctrlKey: true });
    expect(Array.from(table.querySelectorAll("thead th"), (header) => (
      header.getAttribute("data-column-key")
    )).slice(0, 3)).toEqual(["code", "quantity", "name"]);
    expect(Array.from(lineRows()[0].cells, (cell) => (
      cell.getAttribute("data-column-key")
    )).slice(0, 3)).toEqual(["code", "quantity", "name"]);

    const codeResizer = within(table).getByRole("button", {
      name: "Modificar ancho Código",
    });
    fireEvent.keyDown(codeResizer, { key: "ArrowRight" });
    expect(table.querySelector('col[data-column-key="code"]')).toHaveStyle({ width: "158px" });

    const firstLine = lineRows()[0];
    expect(firstLine.querySelector('[data-column-key="code"]'))
      .not.toHaveClass("sales-document-line-number");
    for (const column of ["quantity", "price", "discount", "total"]) {
      expect(firstLine.querySelector(`[data-column-key="${column}"]`))
        .toHaveClass("sales-document-line-number");
    }
  });

  it.each([false, true])("supports the operational SaleScreen shortcuts in the Ctrl+F document window (immediate checkout: %s)", async (immediateCheckout) => {
    configureDocumentApi([{
      id: "product-1",
      code: "P-001",
      name: "Producto uno",
      salePrice: 10,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }, {
      id: "product-2",
      code: "P-002",
      name: "Producto dos",
      salePrice: 5,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }, {
      id: "product-3",
      code: "P-003",
      name: "Producto por paquete",
      salePrice: 2,
      packageQuantity: 6,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }], [], documentOperationSecurity, [{
      id: "customer-1",
      clientId: "C-001",
      fiscalName: "Cliente Fiscal SL",
      documentNumber: "B11111111",
      paymentTermDays: 30,
    }, {
      id: "customer-2",
      clientId: "C-002",
      fiscalName: "Cliente Dos SL",
      documentNumber: "B22222222",
      paymentTermDays: 15,
    }]);

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
    />);

    const quickEntry = await screen.findByLabelText(/entrada.*c.digo/i);
    fireEvent.keyDown(window, { key: "End" });
    const customerDialog = screen.getByRole("dialog", { name: /seleccionar cliente/i });
    const customerSearch = within(customerDialog).getByRole("textbox", {
      name: /buscar cliente/i,
    });
    const firstCustomer = within(customerDialog).getByRole("option", {
      name: /cliente fiscal sl/i,
    });
    const secondCustomer = within(customerDialog).getByRole("option", {
      name: /cliente dos sl/i,
    });
    expect(firstCustomer).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(customerSearch, { key: "ArrowDown" });
    expect(secondCustomer).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(customerSearch, { key: "Insert" });
    expect(screen.queryByRole("dialog", { name: /seleccionar cliente/i }))
      .not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /cliente.*dos sl/i })).toBeVisible();

    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);
    let firstLine = screen.getByText("Producto uno").closest("tr") as HTMLElement;
    expect(firstLine).toHaveClass("selected");
    expect(within(firstLine).queryByRole("button", { name: /cantidad/i }))
      .not.toBeInTheDocument();
    const lineHeader = document.querySelector<HTMLElement>(".sales-document-line-head")!;
    expect(within(lineHeader).getByText("Descuento")).toBeVisible();
    expect(within(lineHeader).queryByText("Acciones")).not.toBeInTheDocument();
    expect(screen.getByText(/^Cantidad: 1$/)).toBeVisible();

    fireEvent.change(quickEntry, { target: { value: "3" } });
    fireEvent.keyDown(quickEntry, { key: "Pause" });
    expect(within(firstLine).getByText("3")).toBeInTheDocument();

    fireEvent.change(quickEntry, { target: { value: "2" } });
    fireEvent.keyDown(quickEntry, { key: "+", code: "NumpadAdd", ctrlKey: true });
    expect(within(firstLine).getByText("5")).toBeInTheDocument();
    fireEvent.change(quickEntry, { target: { value: "1" } });
    fireEvent.keyDown(quickEntry, { key: "-", code: "NumpadSubtract", ctrlKey: true });
    expect(within(firstLine).getByText("4")).toBeInTheDocument();

    fireEvent.change(quickEntry, { target: { value: "2" } });
    fireEvent.keyDown(quickEntry, { key: "+", code: "NumpadAdd" });
    expect(screen.getByText(/^Cantidad: 2$/)).toBeVisible();
    fireEvent.change(quickEntry, { target: { value: "P-002" } });
    fireEvent.submit(quickEntry.closest("form")!);
    const secondLine = screen.getByText("Producto dos").closest("tr") as HTMLElement;
    expect(within(secondLine).getByText("2")).toBeInTheDocument();
    expect(secondLine).toHaveClass("selected");
    fireEvent.keyDown(window, { key: "ArrowUp" });
    expect(firstLine).toHaveClass("selected");

    fireEvent.change(quickEntry, { target: { value: "2" } });
    fireEvent.keyDown(quickEntry, { key: "*", code: "NumpadMultiply" });
    expect(screen.getByText(/^Cantidad: 2 paquetes$/)).toBeVisible();
    fireEvent.change(quickEntry, { target: { value: "P-003" } });
    fireEvent.submit(quickEntry.closest("form")!);
    const packageLine = screen.getByText("Producto por paquete").closest("tr") as HTMLElement;
    expect(within(packageLine).getByText("12")).toBeInTheDocument();

    fireEvent.change(quickEntry, { target: { value: "Producto" } });
    fireEvent.keyDown(quickEntry, { key: "Delete" });
    const productDialog = screen.getByRole("dialog", { name: /buscador de productos/i });
    fireEvent.keyDown(window, { key: "PageDown" });
    expect(screen.queryByRole("dialog", { name: "COBRO" })).not.toBeInTheDocument();
    const productSearch = within(productDialog).getByRole("combobox");
    const productOptions = within(productDialog).getAllByRole("option");
    expect(productOptions[0]).toHaveAttribute("aria-selected", "true");
    expect(within(productDialog).getByText("Añadir")).toBeVisible();
    expect(within(productDialog).queryByText("Añadir al ticket")).not.toBeInTheDocument();

    fireEvent.keyDown(productSearch, { key: "Enter" });
    const informationDialog = await screen.findByRole("dialog", { name: "Producto uno" });
    expect(within(informationDialog).getByText(/añadir al carrito/i)).toBeVisible();
    fireEvent.keyDown(informationDialog, { key: "Escape" });

    const returnedProductDialog = await screen.findByRole("dialog", {
      name: /buscador de productos/i,
    });
    const returnedProductSearch = within(returnedProductDialog).getByRole("combobox");
    const returnedProductOptions = within(returnedProductDialog).getAllByRole("option");
    expect(returnedProductOptions[0]).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(returnedProductSearch, { key: "ArrowDown" });
    expect(returnedProductOptions[1]).toHaveAttribute("aria-selected", "true");
    fireEvent.keyDown(returnedProductSearch, { key: "Insert" });
    expect(screen.queryByRole("dialog", { name: /buscador de productos/i }))
      .not.toBeInTheDocument();
    expect(within(secondLine).getByText("3")).toBeVisible();

    let shortcutConsumed = false;
    // Use PageDown on the first enabled render, before passive listener synchronization.
    const checkoutObserver = new MutationObserver(() => {
      const checkout = screen.queryByRole("button", { name: /confirmar y cobrar/i });
      if (!(checkout instanceof HTMLButtonElement) || checkout.disabled) return;
      checkoutObserver.disconnect();
      shortcutConsumed = !window.dispatchEvent(new KeyboardEvent("keydown", {
        key: "PageDown", bubbles: true, cancelable: true,
      }));
    });
    try {
      if (immediateCheckout) {
        checkoutObserver.observe(document.body, { subtree: true, childList: true, attributes: true });
        await waitFor(() => expect(shortcutConsumed).toBe(true));
      } else {
        await waitFor(() => expect(
          screen.getByRole("button", { name: /confirmar y cobrar/i }),
        ).toBeEnabled());
        expect(fireEvent.keyDown(window, { key: "PageDown" })).toBe(false);
      }
    } finally {
      checkoutObserver.disconnect();
    }
    expect(await screen.findByRole("dialog", { name: "COBRO" })).toBeInTheDocument();
  });

  it.each(["KEYBOARD", "TOUCH"] as const)("preserves fiscal data and authorization for economic Ctrl+F shortcuts in %s", async (interfaceMode) => {
    const savedBodies: unknown[] = [];
    const delegatedTemporaryNameSecurity = {
      ...documentOperationSecurity,
      operations: documentOperationSecurity.operations.map((operation) => (
        operation.code === "TEMPORARY_NAME"
          ? {
              ...operation,
              permissions: ["ADMIN"],
              requirePermission: true,
              requirePassword: true,
            }
          : operation
      )),
    };
    configureDocumentApi([{
      id: "product-1",
      code: "P-001",
      name: "Producto fiscal",
      salePrice: 10,
      active: true,
      taxesIncluded: true,
      taxRegime: "IVA",
      taxPercentage: 21,
    }], savedBodies, delegatedTemporaryNameSecurity);

    render(<SalesDocumentScreen
      locale="es"
      session={session}
      terminalContext={terminalContext}
      interfaceMode={interfaceMode}
    />);

    const quickEntry = await screen.findByLabelText(/entrada.*c.digo/i);
    fireEvent.keyDown(window, { key: "End" });
    fireEvent.doubleClick(within(screen.getByRole("dialog", {
      name: /seleccionar cliente/i,
    })).getByRole("option", { name: /cliente fiscal sl/i }));
    fireEvent.change(quickEntry, { target: { value: "P-001" } });
    fireEvent.submit(quickEntry.closest("form")!);

    fireEvent.change(quickEntry, { target: { value: "8" } });
    fireEvent.keyDown(quickEntry, { key: "PageUp" });
    let line = screen.getByText("Producto fiscal").closest("tr") as HTMLElement;
    expect(within(line).getByText("8,00")).toBeVisible();
    expect(within(line).getByText("20 %")).toBeVisible();

    fireEvent.change(quickEntry, { target: { value: "10" } });
    fireEvent.keyDown(quickEntry, { key: "/", code: "NumpadDivide" });
    expect(within(line).getByText("9,00")).toBeVisible();
    expect(within(line).getByText("10 %")).toBeVisible();

    fireEvent.keyDown(window, { key: "Home" });
    const nameDialog = screen.getByRole("dialog", { name: /cambiar nombre/i });
    fireEvent.change(within(nameDialog).getByLabelText(/nombre para esta compra/i), {
      target: { value: "Nombre documental" },
    });
    fireEvent.click(within(nameDialog).getByRole("button", { name: "Guardar" }));
    line = screen.getByText("Nombre documental").closest("tr") as HTMLElement;

    fireEvent.keyDown(window, { key: "PageUp", ctrlKey: true });
    const priceDialog = screen.getByRole("dialog", { name: /cambiar precio/i });
    fireEvent.change(within(priceDialog).getByLabelText(/precio para esta compra/i), {
      target: { value: "7" },
    });
    fireEvent.click(within(priceDialog).getByRole("button", { name: "Guardar" }));
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
      "/pos/sale-operation-authorizations/temporary-price",
      expect.objectContaining({
        body: expect.objectContaining({
          productId: "product-1",
          unitPrice: 7,
          cartLineId: expect.any(String),
          authorization: {},
        }),
      }),
    ));
    await waitFor(() => expect(
      screen.queryByRole("dialog", { name: /cambiar precio/i }),
    ).not.toBeInTheDocument());

    fireEvent.keyDown(window, { key: "n", ctrlKey: true });
    const serialDialog = await screen.findByRole("dialog", { name: /n.* de serie/i });
    expect(within(serialDialog).queryAllByRole("group", { name: "Teclado alfanumérico" }))
      .toHaveLength(interfaceMode === "TOUCH" ? 1 : 0);
    fireEvent.change(within(serialDialog).getByLabelText(/unidad 1/i), {
      target: { value: "serie-001" },
    });
    fireEvent.click(within(serialDialog).getByRole("button", { name: "Aceptar" }));

    await waitFor(() => expect(
      screen.getByRole("button", { name: "Guardar borrador" }),
    ).toBeEnabled());
    fireEvent.click(screen.getByRole("button", { name: "Guardar borrador" }));

    const authorizationDialog = await screen.findByRole("dialog", {
      name: /autorizaci.n de la venta/i,
    });
    expect(within(authorizationDialog).queryAllByRole("group", { name: "Teclado alfanumérico" }))
      .toHaveLength(interfaceMode === "TOUCH" ? 1 : 0);
    fireEvent.change(within(authorizationDialog).getByLabelText("Usuario autorizador"), {
      target: { value: "supervisor" },
    });
    fireEvent.change(within(authorizationDialog).getByLabelText("Contraseña del autorizador"), {
      target: { value: "secreto" },
    });
    fireEvent.click(within(authorizationDialog).getByRole("button", {
      name: /confirmar y continuar/i,
    }));

    await waitFor(() => expect(savedBodies).toHaveLength(1));
    expect(savedBodies[0]).toMatchObject({
      completionMode: "DRAFT",
      operationAuthorizations: {
        TEMPORARY_NAME: {
          authorizerUsername: "supervisor",
          authorizerPassword: "secreto",
        },
      },
      lines: [{
        productoId: "product-1",
        nombre: "Nombre documental",
        precioUnitario: "7.00",
        descuento: "10.00",
        serialNumbers: ["serie-001"],
        temporaryNameOverride: true,
        temporaryPriceOverride: true,
        cartLineId: expect.any(String),
        temporaryPriceAuthorizationToken: "temporary-price-proof",
      }],
    });
  });
});
