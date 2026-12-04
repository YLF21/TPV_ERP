// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { renderToStaticMarkup } from "react-dom/server";
import { previewExport } from "../export/previewExport";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  buildDocumentReports,
  buildReportColumnDefinitions,
  buildTicketReportCounters,
  canCancelSelectedTicket,
  canConfirmSalesInvoiceRectification,
  canConvertSelectedTicketToInvoice,
  canManageSalesInvoiceRectification,
  canOpenOperationalTimeline,
  formatReportDisplayValue,
  isPurchaseDocumentReport,
  isWarehouseDocumentReport,
  moveVisibleReportColumn,
  normalizeRequiredTotal,
  reportExportColumnKeys,
  reportAttributeLabelKey,
  reportTableKey,
  quickDateRange,
  salesReportResponseError,
  salesReportAccess,
  sortReportRows,
  supportsCustomerDisplayToggle,
  visibleSalesReports,
  SalesReportScreen
} from "./SalesReportScreen";
import { SalesActivityPanel } from "./SalesActivityPanel";
import {
  moveTableColumnByKeyboard,
  reorderTableColumns,
  resizeTableColumn,
  toggleTableColumnVisibility,
  visibleTableColumns
} from "./tableLayoutPreferences";
import type { TableLayout } from "./tableLayoutPreferences";
import type { UseTableLayoutPreferenceResult } from "./useTableLayoutPreference";
import type { TerminalContext, UserSession } from "../types";
import { defaultHardwareConfig } from "../hardware/hardware";
import { createTranslator } from "../i18n/LocalizedMessages";

const session: UserSession = {
  username: "admin",
  displayName: "ADMIN",
  permissions: ["GESTION_VENTAS", "GESTION_CUENTAS"]
};

const terminalContext: TerminalContext = {
  storeName: "Tienda Principal",
  terminalCode: "01"
};

function createTableLayoutController(
  initialLayout: TableLayout<string>
): UseTableLayoutPreferenceResult<string> {
  let layout = initialLayout;
  return {
    get layout() {
      return layout;
    },
    ready: true,
    replaceLayout(nextLayout) {
      layout = nextLayout;
    },
    reorderColumns(draggedKey, targetKey) {
      layout = reorderTableColumns(layout, draggedKey, targetKey);
    },
    moveColumn(columnKey, direction) {
      layout = moveTableColumnByKeyboard(layout, columnKey, direction);
    },
    resizeColumn(columnKey, width) {
      layout = resizeTableColumn(layout, columnKey, width);
    },
    toggleColumnVisibility(columnKey) {
      layout = toggleTableColumnVisibility(layout, columnKey);
    }
  };
}

afterEach(() => {
  cleanup();
  localStorage.clear();
});

describe("SalesReportScreen", () => {
  it("opens the historical Excel from the real empty sales documents toolbar in Gestion", () => {
    const t = createTranslator("es");
    const request = vi.fn().mockImplementation((path: string) => path === "/sales-activity/filter-options"
      ? Promise.resolve({ earliestDate: "2020-01-01", currentDate: "2026-12-04" })
      : Promise.resolve({ items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
        total: "0.00", dateFrom: "2026-12-04", dateTo: "2026-12-04", currentDate: "2026-12-04" }));
    render(<SalesReportScreen app="gestion" locale="es"
      session={{ ...session, permissions: ["GESTION_VENTAS"], accessToken: "token" }}
      terminalContext={terminalContext} initialReport="salesReport.salesDocuments" request={request}
      onBack={vi.fn()} onLocaleChange={vi.fn()} />);
    expect(screen.queryByRole("button", { name: t("salesReport.moreActions") })).not.toBeInTheDocument();
    const historicalExcel = screen.getByRole("button", { name: t("migratedReportExport.action") });
    expect(historicalExcel).toBeEnabled();
    fireEvent.click(historicalExcel);
    expect(screen.getByRole("dialog", { name: t("migratedReportExport.title") })).toBeInTheDocument();
    expect(screen.getByText(t("migratedReportExport.scopeSales"))).toBeInTheDocument();
  });

  it.each([
    ["salesReport.tickets", ["GESTION_VENTAS"], "migratedReportExport.scopeSales"],
    ["salesReport.inputInvoices", ["GESTION_PRODUCTO"], "migratedReportExport.scopePurchases"]
  ] as const)("opens the historical Excel for %s in Gestion", (initialReport, permissions, scopeKey) => {
    const t = createTranslator("es");
    const request = vi.fn().mockResolvedValue({ items: [], nextCursor: null, hasMore: false });
    render(<SalesReportScreen app="gestion" locale="es"
      session={{ ...session, permissions: [...permissions], accessToken: "token" }}
      terminalContext={terminalContext} initialReport={initialReport} request={request}
      onBack={vi.fn()} onLocaleChange={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: t("salesReport.moreActions") }));
    fireEvent.click(screen.getByRole("menuitem", { name: t("migratedReportExport.action") }));
    expect(screen.getByRole("dialog", { name: t("migratedReportExport.title") })).toBeInTheDocument();
    expect(screen.getByText(t(scopeKey))).toBeInTheDocument();
  });

  it("keeps the migrated Excel out of Venta", () => {
    const t = createTranslator("es");
    render(<SalesReportScreen app="venta" locale="es"
      session={{ ...session, accessToken: "token" }} terminalContext={terminalContext}
      initialReport="salesReport.tickets" request={vi.fn().mockResolvedValue({ items: [], nextCursor: null, hasMore: false })}
      onBack={vi.fn()} onLocaleChange={vi.fn()} />);
    fireEvent.click(screen.getByRole("button", { name: t("salesReport.moreActions") }));
    expect(screen.queryByRole("menuitem", { name: t("migratedReportExport.action") })).not.toBeInTheDocument();
  });

  it("only enables cancellation for a selected confirmed ticket and an authorized role", () => {
    const confirmedTicket = {
      __documentId: "ticket-1",
      __documentStatus: "CONFIRMADO",
      ticket: "T-001",
      status: "salesReport.status.confirmed",
      invoiced: "",
      total: "10.00"
    };
    expect(canCancelSelectedTicket(
      { permissions: ["GESTION_CUENTAS"] },
      "salesReport.tickets",
      confirmedTicket
    )).toBe(true);
    expect(canCancelSelectedTicket(
      { permissions: ["VENTA"] },
      "salesReport.tickets",
      { ...confirmedTicket, __documentStatus: "ANULADO" }
    )).toBe(false);
    expect(canCancelSelectedTicket(
      { permissions: ["GESTION_PRODUCTO"] },
      "salesReport.tickets",
      confirmedTicket
    )).toBe(false);
  });

  it("only enables ticket conversion for a selected confirmed ticket and an authorized role", () => {
    const confirmedTicket = {
      __documentId: "ticket-1",
      __documentStatus: "CONFIRMADO",
      ticket: "T-001",
      status: "salesReport.status.confirmed",
      invoiced: "",
      total: "10.00"
    };
    expect(canConvertSelectedTicketToInvoice(
      { permissions: ["GESTION_VENTAS"] },
      "salesReport.tickets",
      confirmedTicket
    )).toBe(true);
    expect(canConvertSelectedTicketToInvoice(
      { permissions: ["GESTION_VENTAS"] },
      "salesReport.tickets",
      { ...confirmedTicket, __documentStatus: "BORRADOR" }
    )).toBe(false);
    expect(canConvertSelectedTicketToInvoice(
      { permissions: ["GESTION_CUENTAS"] },
      "salesReport.tickets",
      confirmedTicket
    )).toBe(false);
    expect(canConvertSelectedTicketToInvoice(
      { permissions: ["GESTION_VENTAS"] },
      "salesReport.invoices",
      confirmedTicket
    )).toBe(false);
  });

  it("enables the conversion button after selecting a confirmed ticket in the report", async () => {
    const now = new Date();
    const today = [
      now.getFullYear(),
      String(now.getMonth() + 1).padStart(2, "0"),
      String(now.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales/operation-security") {
        return Promise.resolve({
          storeId: "store-1",
          version: 1,
          operations: [{
            code: "CONVERT_TICKET_TO_INVOICE",
            category: "TICKET",
            shortcuts: ["F12"],
            permissions: ["GESTION_VENTAS"],
            defaultRequirePermission: true,
            defaultRequirePassword: false,
            requirePermission: true,
            requirePassword: false,
            customized: false
          }, {
            code: "CANCEL_TICKET",
            category: "TICKET",
            shortcuts: ["F11"],
            permissions: ["GESTION_VENTAS"],
            defaultRequirePermission: true,
            defaultRequirePassword: true,
            requirePermission: true,
            requirePassword: true,
            customized: false
          }]
        });
      }
      if (path.startsWith("/document-reports/tickets")) {
        return Promise.resolve({ items: [{
          id: "ticket-1",
          tipo: "TICKET",
          estado: "CONFIRMADO",
          numero: "T-001",
          numTicket: "T-001",
          fecha: today,
          total: "12.10",
          effectiveTotal: "12.10",
          customerCode: "C-0005",
          customerName: "Cliente Cinco",
          lifecycleStatus: "CONFIRMED"
        }, {
          id: "ticket-returned",
          tipo: "TICKET",
          estado: "CONFIRMADO",
          numero: "T-RETURNED",
          fecha: today,
          total: "1000000.00",
          effectiveTotal: "0.00",
          invoiceNumber: "FV-RETURNED",
          lifecycleStatus: "RETURNED"
        }, {
          id: "ticket-invoiced",
          tipo: "TICKET",
          estado: "CONFIRMADO",
          numero: "T-INVOICED",
          fecha: today,
          total: "20.00",
          effectiveTotal: "20.00",
          invoiceNumber: "FV-ACTIVE",
          lifecycleStatus: "INVOICED"
        }, {
          id: "ticket-cancelled",
          tipo: "TICKET",
          estado: "ANULADO",
          numero: "T-CANCELLED",
          fecha: today,
          total: "50.00",
          effectiveTotal: "0.00",
          lifecycleStatus: "CANCELLED"
        }], nextCursor: null, hasMore: false });
      }
      if (path === "/warehouses") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    const { container } = render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        initialReport="salesReport.tickets"
        request={request}
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(screen.queryByRole("button", { name: "Anular ticket" })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Más acciones" }));
    const cancelButton = screen.getByRole("menuitem", { name: "Anular ticket" });
    const convertButton = screen.getByRole("menuitem", { name: "Convertir ticket a factura" });
    expect(convertButton).toBeDisabled();
    expect(cancelButton).toBeDisabled();
    await waitFor(() => expect(container.querySelector("tbody tr")).not.toBeNull());
    expect(screen.getByText("Tickets facturados: 1")).toBeVisible();
    expect(screen.getByText("Tickets anulados: 1")).toBeVisible();
    expect(screen.getByText(/Total:.*32,10/)).toBeVisible();
    expect(screen.getByText("C-0005")).toBeVisible();
    fireEvent.click(screen.getByRole("button", { name: "Mostrar nombre del cliente" }));
    expect(screen.getByText("Cliente Cinco")).toBeVisible();
    expect(screen.getByRole("button", { name: "Mostrar código del cliente" })).toBeVisible();
    expect(localStorage.getItem(
      "tpv-erp:venta:user:admin:customer-display:salesReport.tickets"
    )).toBe("name");
    expect(container.querySelector('th[data-column-key="total"]')).toHaveClass("report-column-numeric");
    expect(container.querySelector('td[data-column-key="total"]')).toHaveClass("report-column-numeric");
    fireEvent.click(container.querySelector("tbody tr")!);
    await waitFor(() => expect(convertButton).toBeEnabled());
    expect(cancelButton).toBeEnabled();
  });

  it("counts active invoiced and cancelled tickets without treating full returns as invoiced", () => {
    expect(buildTicketReportCounters([
      { status: "salesReport.status.invoiced" },
      { status: "salesReport.status.partiallyReturned" },
      { status: "salesReport.status.returned" },
      { status: "salesReport.status.ticketCancelled" }
    ])).toEqual({ invoiced: 2, cancelled: 1 });
  });

  it("ordena importes y alterna periodos rápidos de forma determinista", () => {
    const rows = [{ total: "10,50" }, { total: "2,25" }, { total: "100,00" }];
    expect(sortReportRows(rows, { attribute: "total", direction: "asc" }, "es")
      .map((row) => row.total)).toEqual(["2,25", "10,50", "100,00"]);
    expect(quickDateRange("week", new Date(2026, 6, 29))).toEqual({
      dateFrom: "2026-07-27",
      dateTo: "2026-07-29"
    });
    expect(quickDateRange("month", new Date(2026, 6, 29))).toEqual({
      dateFrom: "2026-07-01",
      dateTo: "2026-07-29"
    });
  });
  it("formats every report amount as euros and preserves non-monetary values", () => {
    expect(formatReportDisplayValue("pending", "-12.10", "es")).toBe(
      new Intl.NumberFormat("es-ES", {
        style: "currency",
        currency: "EUR",
        minimumFractionDigits: 2,
        maximumFractionDigits: 2
      }).format(-12.1)
    );
    expect(formatReportDisplayValue("total", "60.50", "en")).toContain("€");
    expect(formatReportDisplayValue("total", "1,018.96", "es")).toContain("1.018,96");
    expect(formatReportDisplayValue("productCount", "60.50", "es")).toBe("60.50");
  });

  it("uses explicit purchase and sale labels for warehouse totals", () => {
    expect(reportAttributeLabelKey("salesReport.warehouseOutputs", "total"))
      .toBe("salesReport.column.saleTotal");
    expect(reportAttributeLabelKey("salesReport.inputWarehouse", "total"))
      .toBe("salesReport.column.purchaseTotal");
    expect(reportAttributeLabelKey("salesReport.invoices", "total"))
      .toBe("salesReport.column.total");
  });

  it("extracts actionable backend details from failed exports", async () => {
    const response = new Response(JSON.stringify({
      detail: "La configuración de columnas no se puede exportar"
    }), {
      status: 400,
      headers: { "Content-Type": "application/problem+json" }
    });
    expect(await salesReportResponseError(response))
      .toBe("La configuración de columnas no se puede exportar");
    expect(await salesReportResponseError(new Response("", { status: 503 }))).toBe("HTTP 503");
  });

  it("maps existing warehouse endpoints into output and input warehouse reports", () => {
    const reports = buildDocumentReports(
      [],
      [],
      [],
      [
        {
          id: "warehouse-output-1",
          number: "SAL-0001",
          date: "2026-07-05",
          warehouseId: "warehouse-1",
          destination: "Rotura",
          concept: "Salida por rotura",
          status: "CONFIRMADA",
          lines: [{
            productId: "product-1",
            quantity: 3,
            saleUnitPrice: 10.25,
            saleTotal: 30.75
          }]
        }
      ],
      [
        {
          id: "movement-1",
          productId: "product-1",
          warehouseId: "warehouse-1",
          userId: "user-1",
          type: "ALBARAN_ENTRADA",
          quantity: "8.000",
          reason: "Entrada proveedor",
          createdAt: "2026-07-05T10:30:00Z"
        }
      ],
      [
        {
          id: "warehouse-input-1",
          number: "ENT-0001",
          date: "2026-07-06",
          warehouseId: "warehouse-1",
          supplierId: "supplier-1",
          origin: "Proveedor General",
          concept: "Entrada por compra",
          status: "CONFIRMADA",
          lines: [{
            productId: "product-1",
            quantity: 6,
            purchaseUnitPrice: 4.2,
            purchaseTotal: 25.2
          }]
        }
      ],
      session,
      terminalContext,
      [{ id: "warehouse-1", name: "GENERAL" }]
    );

    expect(reports["salesReport.warehouseOutputs"]?.rows).toEqual([
      expect.objectContaining({
        date: "05/07/2026",
        output: "SAL-0001",
        warehouse: "GENERAL",
        productCount: "3",
        comment: "Salida por rotura",
        reason: "Rotura",
        total: "30.75"
      })
    ]);
    expect(reports["salesReport.inputWarehouse"]?.rows).toEqual([
      expect.objectContaining({
        date: "06/07/2026",
        time: "",
        input: "ENT-0001",
        warehouse: "GENERAL",
        productCount: "6",
        comment: "Entrada por compra",
        origin: "Proveedor General",
        total: "25.20"
      })
    ]);
  });

  it("sums every historical line in warehouse input and output reports", () => {
    const reports = buildDocumentReports(
      [],
      [],
      [],
      [{
        id: "output",
        number: "SAL-2",
        date: "2026-07-07",
        warehouseId: "warehouse-1",
        lines: [
          { quantity: 2, saleUnitPrice: 10.25, saleTotal: 20.5 },
          { quantity: 3, saleUnitPrice: 5, saleTotal: 15 }
        ]
      }],
      [],
      [{
        id: "input",
        number: "ENT-2",
        date: "2026-07-07",
        warehouseId: "warehouse-1",
        lines: [
          { quantity: 2, purchaseUnitPrice: 4.2, purchaseTotal: 8.4 },
          { quantity: 3, purchaseUnitPrice: 2, purchaseTotal: 6 }
        ]
      }],
      session,
      terminalContext,
      [{ id: "warehouse-1", nombre: "ALMACÉN CENTRAL" }]
    );

    expect(reports["salesReport.warehouseOutputs"]?.rows[0]).toEqual(expect.objectContaining({
      warehouse: "ALMACÉN CENTRAL",
      productCount: "5",
      total: "35.50"
    }));
    expect(reports["salesReport.inputWarehouse"]?.rows[0]).toEqual(expect.objectContaining({
      warehouse: "ALMACÉN CENTRAL",
      productCount: "5",
      total: "14.40"
    }));
  });

  it("calculates warehouse totals from unit prices when the API omits derived line totals", () => {
    const reports = buildDocumentReports(
      [],
      [],
      [],
      [{
        id: "output",
        warehouseId: "warehouse-1",
        lines: [{ quantity: 3, saleUnitPrice: 10.25 }]
      }],
      [],
      [{
        id: "input",
        warehouseId: "warehouse-1",
        lines: [{ quantity: 4, purchaseUnitPrice: 4.2 }]
      }],
      session,
      terminalContext
    );

    expect(reports["salesReport.warehouseOutputs"]?.rows[0]?.total).toBe("30.75");
    expect(reports["salesReport.inputWarehouse"]?.rows[0]?.total).toBe("16.80");
  });

  it("separates warehouse and purchase document creation reports", () => {
    expect(isWarehouseDocumentReport("salesReport.warehouseOutputs")).toBe(true);
    expect(isWarehouseDocumentReport("salesReport.inputWarehouse")).toBe(true);
    expect(isWarehouseDocumentReport("salesReport.inputInvoices")).toBe(false);
    expect(isWarehouseDocumentReport("salesReport.inputDeliveryNotes")).toBe(false);
    expect(isWarehouseDocumentReport("salesReport.dailySales")).toBe(false);
    expect(isWarehouseDocumentReport("salesReport.invoices")).toBe(false);
    expect(isPurchaseDocumentReport("salesReport.inputInvoices")).toBe(true);
    expect(isPurchaseDocumentReport("salesReport.inputDeliveryNotes")).toBe(true);
    expect(isPurchaseDocumentReport("salesReport.inputWarehouse")).toBe(false);
  });

  it("keeps accounts read-only and grants purchase creation to product and warehouse", () => {
    expect(salesReportAccess({ permissions: ["GESTION_PRODUCTO"] }).purchaseWrite).toBe(true);
    expect(salesReportAccess({ permissions: ["GESTION_ALMACEN"] }).purchaseWrite).toBe(true);
    expect(salesReportAccess({ permissions: ["GESTION_CUENTAS"] }).purchaseWrite).toBe(false);
    expect(salesReportAccess({ permissions: ["GESTION_VENTAS"] }).purchases).toBe(false);
    expect(visibleSalesReports({ permissions: ["GESTION_PRODUCTO"] }).all).toEqual([
      "salesReport.inputInvoices",
      "salesReport.inputDeliveryNotes"
    ]);
  });

  it("uses current warehouse purchases and excludes legacy commercial purchases", () => {
    const reports = buildDocumentReports(
      [],
      [
        {
          tipo: "FACTURA_VENTA",
          estado: "PENDIENTE",
          numero: "FV-1",
          numeroExterno: "Pedido web",
          fecha: "2026-07-10",
          total: "121.00",
          pendiente: "21.00",
          clienteCodigo: "C-1",
          clienteNombre: "Cliente Uno"
        },
        {
          tipo: "FACTURA_ENTRADA",
          estado: "PARCIAL",
          numero: "FC-1",
          numeroExterno: "Proveedor ref",
          fecha: "2026-07-11",
          fechaVencimiento: "2026-08-11",
          total: "50.00",
          pendiente: "12.50",
          proveedorCodigo: "P-1",
          proveedorNombre: "Proveedor Uno",
          almacenNombre: "GENERAL"
        }
      ],
      [
        {
          tipo: "ALBARAN_VENTA",
          estado: "CONFIRMADO",
          numero: "AV-1",
          fecha: "2026-07-12",
          total: "10.00",
          clienteCodigo: "C-2",
          clienteNombre: "Cliente Dos"
        },
        {
          tipo: "ALBARAN_ENTRADA",
          estado: "CONFIRMADO",
          numero: "AC-1",
          fecha: "2026-07-13",
          total: "20.00",
          proveedorCodigo: "P-2",
          proveedorNombre: "Proveedor Dos",
          almacenNombre: "GENERAL",
          lineas: 3
        }
      ],
      [],
      [],
      [
        { id: "current-invoice", documentType: "FACTURA_ENTRADA", number: "FC-NEW", date: "2026-07-11", status: "CONFIRMADO",
          supplierCode: "P-1", supplierName: "Proveedor Uno", warehouseName: "GENERAL", externalNumber: "Proveedor ref",
          subtotal: "100.00", globalDiscount: "10", total: "90.00", lines: [{ quantity: "2", purchaseTotal: "100.00" }] },
        { id: "current-note", documentType: "ALBARAN_ENTRADA", number: "AC-NEW", date: "2026-07-13", status: "BORRADOR",
          supplierCode: "P-2", supplierName: "Proveedor Dos", warehouseName: "GENERAL", subtotal: "20", total: "20",
          lines: [{ quantity: "1.5" }, { quantity: "1.5" }] },
        { id: "current-input", documentType: "ENTRADA_ALMACEN", number: "E-NEW", date: "2026-07-13", total: "5.00" }
      ],
      session,
      terminalContext
    );

    expect(reports["salesReport.invoices"]?.rows).toEqual([
      expect.objectContaining({
        invoice: "FV-1",
        customer: "C-1",
        customerName: "Cliente Uno",
        pending: "21.00",
        comment: "Pedido web"
      })
    ]);
    expect(reports["salesReport.inputInvoices"]?.rows).toEqual([
      expect.objectContaining({
        invoice: "FC-NEW",
        supplier: "P-1",
        supplierName: "Proveedor Uno",
        warehouse: "GENERAL",
        comment: "Proveedor ref",
        subtotal: "100.00", globalDiscount: "10", total: "90.00"
      })
    ]);
    expect(reports["salesReport.deliveryNotes"]?.rows).toEqual([
      expect.objectContaining({
        deliveryNote: "AV-1",
        customer: "C-2",
        customerName: "Cliente Dos"
      })
    ]);
    expect(reports["salesReport.inputDeliveryNotes"]?.rows).toEqual([
      expect.objectContaining({
        deliveryNote: "AC-NEW",
        supplier: "P-2",
        supplierName: "Proveedor Dos",
        warehouse: "GENERAL",
        productCount: "3"
      })
    ]);
    expect(reports["salesReport.inputWarehouse"]?.rows).toHaveLength(1);
    expect(reports["salesReport.inputWarehouse"]?.rows[0].input).toBe("E-NEW");
    for (const key of ["inputInvoices", "inputDeliveryNotes"]) {
      const purchase = reports[`salesReport.${key}`]!;
      for (const absent of ["pending", "dueDate", "base", "tax", "terminal", "user", "time"]) {
        expect(purchase.availableAttributes).not.toContain(absent);
        expect(purchase.rows[0]).not.toHaveProperty(absent);
      }
    }
  });

  it("maps ticket customer, invoice lifecycle and real refund methods without product count", () => {
    const reports = buildDocumentReports(
      [{
        id: "ticket-sale",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "001-260810-00005",
        fecha: "2026-08-10",
        total: "100.00",
        customerCode: "C-0005",
        customerName: "Cliente Cinco",
        invoiceNumber: "FV-2026-00042",
        lifecycleStatus: "PARTIALLY_RETURNED",
        paymentMethods: ["EFECTIVO", "COMPENSACION_DEVOLUCION", "TARJETA", "OTRO"]
      }, {
        id: "ticket-return",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "001-260811-00001",
        fecha: "2026-08-11",
        total: "-25.00",
        lifecycleStatus: "RETURNED",
        refundMethods: ["CASH", "EXCHANGE", "TRANSFER"]
      }, {
        id: "ticket-pending",
        tipo: "TICKET",
        estado: "PARCIAL",
        numero: "001-260811-00002",
        fecha: "2026-08-11",
        total: "50.00",
        paymentMethods: ["EFECTIVO"]
      }, {
        id: "ticket-discount",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "001-260811-00003",
        fecha: "2026-08-11",
        total: "10.00",
        paymentMethods: ["DESCUENTO"]
      }, {
        id: "ticket-exchange-only",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "001-260811-00004",
        fecha: "2026-08-11",
        total: "-10.00",
        lifecycleStatus: "RETURNED",
        refundMethods: ["EXCHANGE"]
      }],
      [], [], [], [], [], session, terminalContext
    );

    const report = reports["salesReport.tickets"];
    expect(report?.availableAttributes).not.toContain("productCount");
    expect(report?.defaultVisibleAttributes).not.toContain("productCount");
    expect(report?.rows[0]).toEqual(expect.objectContaining({
      customer: "C-0005",
      customerName: "Cliente Cinco",
      invoiced: "FV-2026-00042",
      status: "salesReport.status.partiallyReturned",
      payment: "EFECTIVO + TARJETA"
    }));
    expect(report?.rows[1]).toEqual(expect.objectContaining({
      status: "salesReport.status.returned",
      payment: "EFECTIVO + TRANSFERENCIA"
    }));
    expect(report?.rows[2]).toEqual(expect.objectContaining({
      payment: "EFECTIVO + salesReport.payment.pending"
    }));
    expect(report?.rows[3]).toEqual(expect.objectContaining({ payment: "DESCUENTO" }));
    expect(report?.rows[4]).toEqual(expect.objectContaining({ payment: "—" }));
  });

  it("distinguishes member balance from return credit in ticket reports", () => {
    const reports = buildDocumentReports(
      [{
        id: "ticket-member-balance",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-SALDO-1",
        fecha: "2026-08-21",
        total: "45.00",
        memberBalance: "5.00",
        paymentMethods: ["SALDO_MIEMBRO"]
      }, {
        id: "ticket-member-balance-internal",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-SALDO-2",
        fecha: "2026-08-21",
        total: "30.00",
        paymentMethods: ["MEMBER_BALANCE"]
      }, {
        id: "ticket-return-credit",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-ABONO-1",
        fecha: "2026-08-21",
        total: "-20.00",
        refundMethods: ["CREDITO_DEVOLUCION"]
      }, {
        id: "ticket-return-credit-internal",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-ABONO-2",
        fecha: "2026-08-21",
        total: "-10.00",
        refundMethods: ["MEMBER_CREDIT"]
      }],
      [],
      [],
      [],
      [],
      [],
      session,
      terminalContext
    );

    const rows = reports["salesReport.tickets"]?.rows ?? [];
    expect(rows).toHaveLength(4);
    expect(rows[0]).toEqual(expect.objectContaining({
      memberBalance: "5.00",
      payment: "salesReport.payment.memberBalance"
    }));
    expect(rows[1]).toEqual(expect.objectContaining({
      payment: "salesReport.payment.memberBalance"
    }));
    expect(rows[2]).toEqual(expect.objectContaining({
      payment: "salesReport.payment.returnCredit"
    }));
    expect(rows[3]).toEqual(expect.objectContaining({
      payment: "salesReport.payment.returnCredit"
    }));
  });

  it("exports both customer identities while keeping one configurable screen column", () => {
    expect(supportsCustomerDisplayToggle("salesReport.tickets")).toBe(true);
    expect(supportsCustomerDisplayToggle("salesReport.deliveryNotes")).toBe(true);
    expect(supportsCustomerDisplayToggle("salesReport.invoices")).toBe(true);
    expect(supportsCustomerDisplayToggle("salesReport.inputInvoices")).toBe(false);
    expect(reportExportColumnKeys(
      "salesReport.invoices",
      ["invoice", "customer", "total"],
      true
    )).toEqual(["invoice", "customer", "customerName", "total"]);
    expect(reportExportColumnKeys(
      "salesReport.deliveryNotes",
      ["deliveryNote", "total"],
      true
    )).toEqual(["deliveryNote", "customer", "customerName", "total"]);
  });

  it("shows Descuento only for the F11 checkout method", () => {
    const reports = buildDocumentReports(
      [{
        id: "ticket-product-discount",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-DISCOUNT-PRODUCT",
        fecha: "2026-08-11",
        total: "90.00",
        descuentoGlobal: "10.00",
        paymentMethods: ["EFECTIVO"]
      }, {
        id: "ticket-f11-discount",
        tipo: "TICKET",
        estado: "CONFIRMADO",
        numero: "T-DISCOUNT-F11",
        fecha: "2026-08-11",
        total: "10.00",
        paymentMethods: ["DESCUENTO"]
      }],
      [], [], [], [], [], session, terminalContext
    );

    expect(reports["salesReport.tickets"]?.rows[0]?.payment).toBe("EFECTIVO");
    expect(reports["salesReport.tickets"]?.rows[1]?.payment).toBe("DESCUENTO");
  });

  it("does not offer invoice conversion or cancellation for invoiced and returned tickets", () => {
    const invoiced = {
      __documentId: "ticket-invoiced",
      __documentStatus: "CONFIRMADO",
      ticket: "T-1",
      status: "salesReport.status.invoiced",
      invoiced: "FV-1",
      total: "100.00"
    };
    const returned = {
      __documentId: "ticket-returned",
      __documentStatus: "CONFIRMADO",
      ticket: "T-2",
      status: "salesReport.status.returned",
      invoiced: "",
      total: "-25.00"
    };

    expect(canConvertSelectedTicketToInvoice(session, "salesReport.tickets", invoiced)).toBe(false);
    expect(canCancelSelectedTicket(session, "salesReport.tickets", invoiced)).toBe(false);
    expect(canConvertSelectedTicketToInvoice(session, "salesReport.tickets", returned)).toBe(false);
    expect(canCancelSelectedTicket(session, "salesReport.tickets", returned)).toBe(false);
  });

  it("uses historical document attribution instead of the active session", () => {
    const reports = buildDocumentReports(
      [{
        id: "ticket-1",
      tipo: "TICKET",
      numero: "T-1",
      fecha: "2026-07-18",
      estado: "ANULADO",
      total: "10.00",
        usuarioNombre: "CAJERO HISTORICO",
        terminalOrigenNombre: "CAJA 02",
        ocurridoEn: "2026-07-18T10:35:00Z"
      }],
      [],
      [],
      [],
      [],
      [],
      session,
      terminalContext
    );

    expect(reports["salesReport.tickets"]?.rows[0]).toEqual(expect.objectContaining({
      __documentId: "ticket-1",
      __documentStatus: "ANULADO",
      ticket: "T-1",
      status: "salesReport.status.ticketCancelled",
      user: "CAJERO HISTORICO",
      terminal: "CAJA 02",
      time: expect.stringMatching(/^\d{2}:\d{2}$/)
    }));
  });

  it("only exposes document activity in management with the matching document permission", () => {
    const row = { __documentId: "document-1" };
    expect(canOpenOperationalTimeline("gestion", { permissions: ["APP_GESTION_ACCESS", "GESTION_VENTAS"] }, "salesReport.tickets", row)).toBe(true);
    expect(canOpenOperationalTimeline("venta", { permissions: ["APP_GESTION_ACCESS", "GESTION_VENTAS"] }, "salesReport.tickets", row)).toBe(false);
    expect(canOpenOperationalTimeline("gestion", { permissions: ["APP_GESTION_ACCESS", "VENTA"] }, "salesReport.tickets", row)).toBe(false);
    expect(canOpenOperationalTimeline("gestion", { permissions: ["APP_GESTION_ACCESS", "GESTION_CUENTAS"] }, "salesReport.inputInvoices", row)).toBe(true);
    expect(canOpenOperationalTimeline("gestion", { permissions: ["APP_GESTION_ACCESS", "GESTION_PRODUCTO"] }, "salesReport.tickets", row)).toBe(false);
    expect(canOpenOperationalTimeline("gestion", { permissions: ["GESTION_VENTAS"] }, "salesReport.tickets", row)).toBe(false);
  });

  it("only manages sales rectifications in APP GESTION with the required state and permission", () => {
    const invoice = {
      __documentId: "invoice-1",
      __documentType: "FACTURA_VENTA",
      __documentStatus: "PAGADO"
    };
    const draft = {
      __documentId: "rectification-1",
      __documentType: "RECTIFICATIVA_VENTA",
      __documentStatus: "BORRADOR"
    };
    const management = { permissions: ["APP_GESTION_ACCESS", "INVOICES_WRITE"] as UserSession["permissions"] };

    expect(canManageSalesInvoiceRectification("gestion", management, "salesReport.invoices", invoice)).toBe(true);
    expect(canManageSalesInvoiceRectification("gestion", management, "salesReport.invoices", draft)).toBe(true);
    expect(canManageSalesInvoiceRectification("venta", management, "salesReport.invoices", invoice)).toBe(false);
    expect(canManageSalesInvoiceRectification("gestion", { permissions: ["INVOICES_WRITE"] }, "salesReport.invoices", invoice)).toBe(false);
    expect(canManageSalesInvoiceRectification("gestion", management, "salesReport.invoices", {
      ...invoice,
      __documentStatus: "BORRADOR"
    })).toBe(false);
    expect(canManageSalesInvoiceRectification("gestion", management, "salesReport.invoices", {
      ...draft,
      __documentStatus: "CONFIRMADO"
    })).toBe(false);
    expect(canManageSalesInvoiceRectification("gestion", management, "salesReport.inputInvoices", invoice)).toBe(false);
    expect(canConfirmSalesInvoiceRectification({ permissions: ["APP_GESTION_ACCESS", "INVOICES_WRITE"] })).toBe(false);
    expect(canConfirmSalesInvoiceRectification({ permissions: ["APP_GESTION_ACCESS", "INVOICES_CONFIRM"] })).toBe(true);
  });

  it("renders the formal report layout chrome", () => {
    const html = renderToStaticMarkup(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={session}
        terminalContext={terminalContext}
        onBack={vi.fn()}
        onLogout={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(html).toContain('class="report-nav"');
    expect(html).toContain('class="module-nav-back-icon"');
    expect(html).toContain('class="module-nav-item-icon"');
    expect(html).toContain('class="report-menu-icon"');
    expect(html).toContain('class="report-brand-back"');
    expect(html).toContain("esPOS VENTA");
    expect(html).toContain("Salidas");
    expect(html).toContain("Entradas");
    expect(html).toContain('sales-activity-toolbar--list');
    expect(html).toContain('class="report-footer-context"');
    expect(html).toContain('class="report-user-button"');
    expect(html).toContain('class="top-date-time"');
    expect(html).toContain("DB:");
    expect(html).toContain("Conexión");
    expect(html).not.toContain("Backend");
    expect(html).not.toContain("SaaS:");
    expect(html).not.toContain("Líneas visibles</span><strong>0");
    expect(html).not.toContain("Cafe molido");
    expect(html).not.toContain("Pan integral");
    expect(html).not.toContain("Aceite oliva");
  });

  it.each([
    "salesReport.deliveryNotes",
    "salesReport.invoices",
    "salesReport.warehouseOutputs",
    "salesReport.inputInvoices",
    "salesReport.inputDeliveryNotes",
    "salesReport.inputWarehouse"
  ])("uses the full-height shared table layout for %s", (reportKey) => {
    const html = renderToStaticMarkup(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, permissions: ["ADMIN"] }}
        terminalContext={terminalContext}
        initialReport={reportKey}
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(html).toContain('class="report-data"');
    expect(html).toContain('class="report-table-region"');
    expect(html).toContain('class="report-total-row"');
    expect(html).toContain(`class="report-table" data-report-key="${reportKey}"`);
    expect(html).toContain('style="width:100%;min-width:');
    expect(html).toContain("Más acciones");
    expect(html).toContain('aria-keyshortcuts="F5"');
    expect(html).toContain('aria-keyshortcuts="F6"');
    expect(html).toContain('aria-keyshortcuts="F7"');
  });

  it("loads the next report page automatically without a load-more button", async () => {
    const today = new Date();
    const todayIso = [
      today.getFullYear(),
      String(today.getMonth() + 1).padStart(2, "0"),
      String(today.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path.startsWith("/document-reports/invoices")) {
        if (path.includes("cursor=invoice-page-2")) {
          return Promise.resolve({
            items: [{
              id: "invoice-2",
              tipo: "FACTURA_VENTA",
              estado: "CONFIRMADO",
              numero: "FV-AUTO-2",
              fecha: todayIso,
              total: "24.20"
            }],
            nextCursor: null,
            hasMore: false
          });
        }
        return Promise.resolve({
          items: [{
            id: "invoice-1", tipo: "FACTURA_VENTA", estado: "CONFIRMADO",
            numero: "FV-AUTO-1", fecha: todayIso, total: "12.10"
          }],
          nextCursor: "invoice-page-2", hasMore: true
        });
      }
      if (path === "/tickets" || path === "/warehouses") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.invoices"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(await screen.findByText("FV-AUTO-2")).toBeVisible();
    const firstRow = screen.getByText("FV-AUTO-1").closest("tr");
    await waitFor(() => expect(firstRow).toHaveFocus());
    expect(firstRow).toHaveAttribute("aria-selected", "true");
    expect(screen.getByText("FV-AUTO-2").closest("tr")).toHaveAttribute("aria-selected", "false");
    expect(request).toHaveBeenCalledWith(
      expect.stringContaining("cursor=invoice-page-2"),
      { token: "token" }
    );
    expect(screen.queryByRole("button", { name: "Cargar más" })).not.toBeInTheDocument();
  });

  it("renders a selected report as embedded APP GESTION content without duplicate navigation", () => {
    const html = renderToStaticMarkup(
      <SalesReportScreen
        app="gestion"
        locale="es"
        session={session}
        terminalContext={terminalContext}
        onBack={vi.fn()}
        onLogout={vi.fn()}
        onLocaleChange={vi.fn()}
        embedded
        initialReport="salesReport.tickets"
      />
    );

    expect(html).toContain('class="report-screen gestion-embedded-module report-screen--desktop report-density-comfortable"');
    expect(html).toContain("Tickets");
    expect(html).not.toContain('class="report-nav"');
    expect(html).not.toContain('class="report-brand-back"');
    expect(html).not.toContain('class="report-user-button"');
  });

  it("renders the reconciled daily sales summary from the new sales activity API", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2024-01-01", currentDate: "2026-07-16" });
      }
      if (path.startsWith("/sales-activity/daily")) {
        return Promise.resolve({
          storeId: "store-1",
          companyName: "EMPRESA PRUEBA",
          storeCode: "001",
          date: "2026-07-16",
          netSalesTotal: "125.00",
          paymentMethods: [
            { method: "EFECTIVO", operationCount: 2, amount: "95.00" },
            { method: "PENDIENTE", operationCount: 1, amount: "30.00" }
          ],
          counts: { sales: 3, returns: 2, cancelled: 4, pending: 5 },
          users: [{
            userId: "user-1", userName: "ANA", netSalesTotal: "125.00",
            paymentMethods: [
              { method: "EFECTIVO", operationCount: 2, amount: "95.00" },
              { method: "PENDIENTE", operationCount: 1, amount: "30.00" }
            ],
            counts: { sales: 3, returns: 2, cancelled: 4, pending: 5 }
          }]
        });
      }
      if (path === "/tickets") {
        return Promise.resolve([]);
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        onBack={vi.fn()}
        onLogout={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    await waitFor(() => expect(request).toHaveBeenCalledWith(
      expect.stringMatching(/^\/sales-activity\/daily\?date=\d{4}-\d{2}-\d{2}$/),
      { token: "token" }
    ));
    expect((await screen.findAllByText(/125,00/)).length).toBeGreaterThanOrEqual(2);
    expect(screen.getAllByText("Efectivo: (2)").length).toBeGreaterThan(0);
    expect(screen.getAllByText("Pendiente de cobro: (1)").length).toBeGreaterThan(0);
    expect(screen.queryByText("Tarjeta")).not.toBeInTheDocument();
    expect(screen.queryByText("T-001 → FV-001")).not.toBeInTheDocument();
    expect(screen.getAllByText("Ventas").length).toBeGreaterThan(0);
    expect(screen.getAllByText("Devoluciones").length).toBeGreaterThan(0);
    expect(screen.getAllByText("Anulados").length).toBeGreaterThan(0);
    expect(screen.getAllByText("Pendientes").length).toBeGreaterThan(0);
    expect(screen.getByText("ANA")).toBeVisible();
  });

  it.each(["venta", "gestion"] as const)("uses one query date and reloads the daily report in %s when it changes", async (app) => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2024-01-01", currentDate: "2026-07-16" });
      }
      if (path.startsWith("/sales-activity/daily")) {
        return Promise.resolve({
          storeId: "store-1", companyName: "EMPRESA", storeCode: "001",
          date: path.split("date=")[1], netSalesTotal: "0.00",
          paymentMethods: [], counts: { sales: 0, returns: 0, cancelled: 0, pending: 0 }, users: []
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app={app}
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    const dateInput = await screen.findByLabelText("Fecha de consulta");
    expect(screen.getAllByLabelText("Fecha de consulta")).toHaveLength(1);
    if (app === "gestion") {
      expect(await within(dateInput.closest("label")!).findByText("Jueves")).toBeVisible();
      const footer = dateInput.closest(".sales-activity-daily-date-footer")!;
      expect(footer).toBeVisible();
      const toolbar = document.querySelector(".sales-activity-toolbar--daily")!;
      expect(toolbar).toHaveClass("gestion-filter-toolbar");
      expect([...toolbar.querySelectorAll(".sales-activity-output-actions button > span")].map((label) => label.textContent)).toEqual(["Imprimir", "Excel", "PDF"]);
    }
    fireEvent.change(dateInput, { target: { value: "2026-07-05" } });
    await waitFor(() => expect(request).toHaveBeenCalledWith(
      "/sales-activity/daily?date=2026-07-05", { token: "token" }
    ));
    if (app === "gestion") expect(within(dateInput.closest("label")!).getByText("Domingo")).toBeVisible();
  });

  it("shows the new daily report error and retries without calculating local totals", async () => {
    let dailyAttempts = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2024-01-01", currentDate: "2026-07-16" });
      }
      if (path.startsWith("/sales-activity/daily")) {
        dailyAttempts += 1;
        return dailyAttempts === 1
          ? Promise.reject(new Error("sin red"))
          : Promise.resolve({
            storeId: "store-1", companyName: "EMPRESA", storeCode: "001",
            date: "2026-07-16", netSalesTotal: "1.00",
            paymentMethods: [{ method: "PENDIENTE", operationCount: 1, amount: "1.00" }],
            counts: { sales: 1, returns: 0, cancelled: 0, pending: 1 }, users: []
          });
      }
      if (path === "/tickets") {
        return Promise.resolve([]);
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    render(<SalesReportScreen app="venta" locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} onBack={vi.fn()} onLocaleChange={vi.fn()} />);
    expect(await screen.findByRole("alert")).toHaveTextContent("sin red");
    expect(screen.queryByText("Total de ventas netas")).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Reintentar" }));
    expect((await screen.findAllByText(/1,00/)).length).toBeGreaterThanOrEqual(2);
    expect(request.mock.calls.filter(([path]) => String(path).startsWith("/sales-activity/daily"))).toHaveLength(2);
  });

  it("fails closed when the store does not return a valid current date", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "" });
      }
      if (path.startsWith("/sales-activity/daily")) {
        throw new Error("daily query must wait for a valid store date");
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="daily"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudo completar la operación.");
    expect(request.mock.calls.filter(([path]) => String(path).startsWith("/sales-activity/daily"))).toHaveLength(0);
    expect(screen.getByLabelText("Fecha de consulta")).toBeDisabled();
  });

  it("localizes a persistent filter error when the locale changes", async () => {
    const request = vi.fn().mockImplementation((path: string) => path === "/sales-activity/filter-options"
      ? Promise.resolve({ earliestDate: "2026-01-01", currentDate: "not-a-date" })
      : Promise.resolve([]));
    const view = render(
      <SalesActivityPanel
        app="venta"
        mode="daily"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudo completar la operación.");
    view.rerender(
      <SalesActivityPanel
        app="venta"
        mode="daily"
        locale="en"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );
    expect(screen.getByRole("alert")).toHaveTextContent("The operation could not be completed.");
  });

  it("renders operations scalars at zero, hides zero methods, and omits redacted cash totals", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/daily")) {
        return Promise.resolve({
          storeId: "store-1", companyName: "EMPRESA", storeCode: "001", date: "2026-08-16",
          netSalesTotal: "1.00", paymentMethods: [{ method: "PERSONALIZADO", operationCount: 1, amount: "1.00" }],
          counts: { sales: 1, returns: 0, cancelled: 0, pending: 0 }, users: [],
          operations: {
            collectedCurrent: "0.00", newPending: "0.00", priorDebtCollected: "0.00", cashInflow: "0.00",
            pendingCollectionsByPaymentMethod: { cash: "0.00", card: "0.00", transfer: "0.00", voucher: "0.00", pending: "0.00", other: "0.00" },
            refundsByPaymentMethod: { cash: "0.00", card: "0.00", transfer: "0.00", voucher: "0.00", pending: "0.00", other: "0.00" },
            openingCashFund: null, cashEntries: "0.00", cashWithdrawals: "0.00", expectedCash: null
          }
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="daily"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    const operations = await screen.findByRole("region", { name: "Operativa del día" });
    expect(operations).toBeVisible();
    expect(within(operations).getByText("Cobros actuales")).toBeVisible();
    expect(screen.getByText(/PERSONALIZADO:/)).toBeVisible();
    expect(within(operations).getByText("Entradas de caja")).toBeVisible();
    expect(within(operations).queryByText("Efectivo")).not.toBeInTheDocument();
    expect(within(operations).queryByText("Fondo inicial")).not.toBeInTheDocument();
    expect(within(operations).queryByText("Efectivo esperado")).not.toBeInTheDocument();
    expect(within(operations).getAllByText(/0,00/).length).toBeGreaterThan(0);
    expect(within(operations).getAllByText("Caja")).toHaveLength(1);
  });

  it("relabels a custom period after a locale change without changing its dates", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      return Promise.resolve([]);
    });
    const view = render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    await waitFor(() => {
      expect(screen.getByLabelText("Desde")).toBeEnabled();
      expect(screen.getByLabelText("Desde")).toHaveValue("2026-08-16");
      expect(screen.getByLabelText("Hasta")).toHaveValue("2026-08-16");
    });
    fireEvent.change(screen.getByLabelText("Desde"), { target: { value: "2026-08-15" } });
    fireEvent.change(screen.getByLabelText("Hasta"), { target: { value: "2026-08-16" } });
    expect(screen.queryByRole("button", { name: "Aplicar" })).not.toBeInTheDocument();
    await waitFor(() => expect(request).toHaveBeenCalledWith(
      "/sales-activity/documents/by-day?dateFrom=2026-08-15&dateTo=2026-08-16&limit=250", { token: "token" }
    ));
    expect(await screen.findByText("15/8/2026 — 16/8/2026")).toBeVisible();

    view.rerender(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="en"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );
    expect(await screen.findByText("15/08/2026 — 16/08/2026")).toBeVisible();
    expect(screen.getByLabelText("From")).toHaveValue("2026-08-15");
    expect(screen.getByLabelText("To")).toHaveValue("2026-08-16");
  });

  it("moves a TODAY document range to the server date after midnight", async () => {
    let dailyRequests = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        dailyRequests += 1;
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-17", dateTo: "2026-08-17",
          currentDate: "2026-08-17"
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="en"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    await waitFor(() => expect(dailyRequests).toBeGreaterThanOrEqual(2));
    expect(request.mock.calls.filter(([path]) => String(path).startsWith("/sales-activity/documents/by-day")))
      .toEqual(expect.arrayContaining([
        ["/sales-activity/documents/by-day?dateFrom=2026-08-17&dateTo=2026-08-17&limit=250", { token: "token" }]
      ]));
  });

  it("fails closed when the daily documents response has an invalid current date", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 0, total: "10.00" }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 0,
          total: "10.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "invalid"
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudo completar la operación.");
    expect(screen.getByRole("button", { name: "Hoy" })).toBeDisabled();
    expect(screen.queryByText("10,00 €")).not.toBeInTheDocument();
  });

  it("restarts DAY pagination on the server date when load more crosses midnight", async () => {
    let pageCalls = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        pageCalls += 1;
        if (pageCalls === 1) {
          return Promise.resolve({
            items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 0, total: "5.00" }],
            nextCursor: "next-day-page", hasMore: true, ticketCount: 1, invoiceCount: 0,
            total: "5.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
          });
        }
        if (pageCalls === 2) {
          return Promise.resolve({
            items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 0, total: "7.00" }],
            nextCursor: null, hasMore: false, ticketCount: 2, invoiceCount: 0,
            total: "12.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-17"
          });
        }
        return Promise.resolve({
          items: [{ date: "2026-08-17", ticketCount: 1, invoiceCount: 0, total: "9.00" }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 0,
          total: "9.00", dateFrom: "2026-08-17", dateTo: "2026-08-17", currentDate: "2026-08-17"
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "Cargar más" }));
    await waitFor(() => expect(pageCalls).toBe(3));
    expect(request.mock.calls).toContainEqual([
      "/sales-activity/documents/by-day?dateFrom=2026-08-17&dateTo=2026-08-17&limit=250",
      { token: "token" }
    ]);
    expect(screen.getAllByText(/9,00/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/5,00/)).not.toBeInTheDocument();
  });

  it("fails closed when load more returns an invalid daily documents current date", async () => {
    let pageCalls = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        pageCalls += 1;
        return Promise.resolve(pageCalls === 1
          ? {
              items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 0, total: "5.00" }],
              nextCursor: "next-day-page", hasMore: true, ticketCount: 1, invoiceCount: 0,
              total: "5.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
            }
          : {
              items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 0, total: "7.00" }],
              nextCursor: null, hasMore: false, ticketCount: 2, invoiceCount: 0,
              total: "12.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "invalid"
            });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "Cargar más" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudo completar la operación.");
    expect(screen.getByRole("button", { name: "Hoy" })).toBeDisabled();
    expect(screen.queryByText(/7,00/)).not.toBeInTheDocument();
  });

  it("moves DOCUMENT TODAY to the server date when the initial page crosses midnight", async () => {
    let documentCalls = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        documentCalls += 1;
        return Promise.resolve({
          items: [{
            id: `document-${documentCalls}`, date: documentCalls === 1 ? "2026-08-16" : "2026-08-17",
            occurredAt: "2026-08-17T10:15:00Z", ticketNumber: "T-001", invoiceNumber: "",
            userName: "ANA", paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO",
            total: documentCalls === 1 ? "5.00" : "9.00"
          }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 0,
          total: documentCalls === 1 ? "5.00" : "9.00",
          dateFrom: documentCalls === 1 ? "2026-08-16" : "2026-08-17",
          dateTo: documentCalls === 1 ? "2026-08-16" : "2026-08-17",
          currentDate: "2026-08-17"
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "Por documento" }));
    await waitFor(() => expect(documentCalls).toBe(2));
    expect(request.mock.calls).toContainEqual([
      "/sales-activity/documents?dateFrom=2026-08-17&dateTo=2026-08-17&limit=250",
      { token: "token" }
    ]);
    expect(screen.getAllByText(/9,00/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/5,00/)).not.toBeInTheDocument();
  });

  it("restarts DOCUMENT pagination on the server date when load more crosses midnight", async () => {
    let documentCalls = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        documentCalls += 1;
        if (documentCalls === 1) {
          return Promise.resolve({
            items: [{ id: "document-first", date: "2026-08-16", occurredAt: null,
              ticketNumber: "T-001", invoiceNumber: "", userName: "ANA",
              paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "5.00" }],
            nextCursor: "next-document-page", hasMore: true, ticketCount: 1, invoiceCount: 0,
            total: "5.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
          });
        }
        if (documentCalls === 2) {
          return Promise.resolve({
            items: [{ id: "document-stale", date: "2026-08-16", occurredAt: null,
              ticketNumber: "T-002", invoiceNumber: "", userName: "ANA",
              paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "7.00" }],
            nextCursor: null, hasMore: false, ticketCount: 2, invoiceCount: 0,
            total: "12.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-17"
          });
        }
        return Promise.resolve({
          items: [{ id: "document-fresh", date: "2026-08-17", occurredAt: null,
            ticketNumber: "T-003", invoiceNumber: "", userName: "ANA",
            paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "9.00" }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 0,
          total: "9.00", dateFrom: "2026-08-17", dateTo: "2026-08-17", currentDate: "2026-08-17"
        });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "Por documento" }));
    fireEvent.click(await screen.findByRole("button", { name: "Cargar más" }));
    await waitFor(() => expect(documentCalls).toBe(3));
    expect(request.mock.calls).toContainEqual([
      "/sales-activity/documents?dateFrom=2026-08-17&dateTo=2026-08-17&limit=250",
      { token: "token" }
    ]);
    expect(screen.getAllByText(/9,00/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/5,00/)).not.toBeInTheDocument();
    expect(screen.queryByText(/7,00/)).not.toBeInTheDocument();
  });

  it("fails closed when DOCUMENT load more returns an invalid current date", async () => {
    let documentCalls = 0;
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        documentCalls += 1;
        return Promise.resolve(documentCalls === 1
          ? {
              items: [{ id: "document-first", date: "2026-08-16", occurredAt: null,
                ticketNumber: "T-001", invoiceNumber: "", userName: "ANA",
                paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "5.00" }],
              nextCursor: "next-document-page", hasMore: true, ticketCount: 1, invoiceCount: 0,
              total: "5.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
            }
          : {
              items: [{ id: "document-invalid", date: "2026-08-16", occurredAt: null,
                ticketNumber: "T-002", invoiceNumber: "", userName: "ANA",
                paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "7.00" }],
              nextCursor: null, hasMore: false, ticketCount: 2, invoiceCount: 0,
              total: "12.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "invalid"
            });
      }
      return Promise.resolve([]);
    });

    render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="es"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "Por documento" }));
    fireEvent.click(await screen.findByRole("button", { name: "Cargar más" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudo completar la operación.");
    expect(screen.getByRole("button", { name: "Hoy" })).toBeDisabled();
    expect(screen.queryByText(/5,00/)).not.toBeInTheDocument();
    expect(screen.queryByText(/7,00/)).not.toBeInTheDocument();
  });

  it("renders the sales document ledger with bottom period filters and Excel-style totals", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2024-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [{ date: "2026-08-16", ticketCount: 1, invoiceCount: 2, total: "100.00" }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 2,
          total: "100.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        return Promise.resolve({
          items: [{
            id: "document-1", date: "2026-08-16", occurredAt: "2026-08-16T10:15:00Z",
            ticketNumber: "T-001", invoiceNumber: "FV-001", userName: "ANA",
            paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "25.00"
          }, {
            id: "document-2", date: "2026-08-16", occurredAt: "2026-08-16T11:00:00Z",
            ticketNumber: "", invoiceNumber: "FV-002", userName: "BRUNO",
            paymentMethods: ["TARJETA"], kind: "SALE", status: "PAGADO", total: "75.00"
          }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 2,
          total: "100.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(<SalesReportScreen app="venta" locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} initialReport="salesReport.salesDocuments" onBack={vi.fn()} onLocaleChange={vi.fn()} />);

    await waitFor(() => expect(request).toHaveBeenCalledWith(
      expect.stringMatching(/^\/sales-activity\/documents\/by-day\?dateFrom=.*&dateTo=.*&limit=250$/),
      { token: "token" }
    ));
    expect(await screen.findByRole("columnheader", { name: "Fecha" })).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Tickets" })).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Facturas" })).toBeVisible();
    expect(screen.getAllByText("2").length).toBeGreaterThanOrEqual(1);
    fireEvent.click(screen.getByRole("button", { name: "Por documento" }));
    expect(await screen.findByRole("columnheader", { name: "Número de ticket" })).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Número de factura" })).toBeVisible();
    expect(screen.getByText("T-001")).toBeVisible();
    expect(screen.getByText("FV-002")).toBeVisible();
    expect(screen.getByText("Tickets: 1")).toBeVisible();
    expect(screen.getByText("Facturas: 2")).toBeVisible();
    expect(screen.getByText(/100,00/)).toBeVisible();
    const dock = screen.getByLabelText("Periodo seleccionado");
    expect(within(dock).getByRole("button", { name: "Hoy" })).toBeVisible();
    expect(within(dock).getByRole("button", { name: "Ayer" })).toBeVisible();
    expect(within(dock).getByRole("button", { name: "Semana actual" })).toBeVisible();
    expect(within(dock).getByLabelText("Desde")).toBeVisible();
    expect(within(dock).getByLabelText("Hasta")).toBeVisible();
    expect(within(dock).queryByRole("button", { name: "Aplicar" })).not.toBeInTheDocument();
  });

  it("localizes integrated document payment methods while preserving custom identifiers", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        return Promise.resolve({
          items: [{
            id: "document-payment-labels", date: "2026-08-16", occurredAt: "2026-08-16T10:15:00Z",
            ticketNumber: "T-001", invoiceNumber: "", userName: "ANA",
            paymentMethods: ["EFECTIVO", "PERSONALIZADO"], kind: "SALE", status: "CONFIRMADO", total: "10.00"
          }],
          nextCursor: null, hasMore: false, ticketCount: 1, invoiceCount: 0,
          total: "10.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      return Promise.resolve([]);
    });

    const view = render(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="en"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );

    fireEvent.click(await screen.findByRole("button", { name: "By document" }));
    expect(await screen.findByText("Cash, PERSONALIZADO")).toBeVisible();
    view.rerender(
      <SalesActivityPanel
        app="venta"
        mode="documents"
        locale="zh"
        username="admin"
        token="token"
        terminalContext={terminalContext}
        request={request}
      />
    );
    expect(screen.getByText("现金, PERSONALIZADO")).toBeVisible();
  });

  it("shows direct output shortcuts and document visualization buttons without a print dialog", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(<SalesReportScreen app="venta" locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} initialReport="salesReport.salesDocuments" onBack={vi.fn()} onLocaleChange={vi.fn()} />);

    expect(await screen.findByRole("button", { name: "Por día" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "Por documento" })).toHaveAttribute("aria-pressed", "false");
    expect(screen.getByRole("button", { name: "Imprimir" })).toHaveAttribute("aria-keyshortcuts", "F5");
    expect(screen.getByRole("button", { name: "Excel" })).toHaveAttribute("aria-keyshortcuts", "F6");
    expect(screen.getByRole("button", { name: "PDF" })).toHaveAttribute("aria-keyshortcuts", "F7");
    expect(screen.queryByText("Opciones de impresión")).not.toBeInTheDocument();
  });

  it.each(["venta", "gestion"] as const)("exports daily Excel and PDF with the same selected-date name in %s", async (app) => {
    const saveFile = vi.mocked(previewExport);
    const previousDesktop = window.tpvDesktop;
    Object.defineProperty(window, "tpvDesktop", {
      configurable: true,
      writable: true,
      value: { reports: { saveFile } }
    });
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(async () =>
      new Response(new Uint8Array([1, 2, 3]), { status: 200 })
    );
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2024-01-01", currentDate: "2026-08-16" });
      }
      if (path.includes("/sales-activity/daily/render")) {
        return Promise.resolve({
          renderedPdf: { contentType: "application/pdf", base64: window.btoa("pdf") },
          renderedImage: null
        });
      }
      if (path.startsWith("/sales-activity/daily")) {
        return Promise.resolve({
          storeId: "store-1", companyName: "EMPRESA", storeCode: "001", date: "2026-08-16",
          netSalesTotal: "0.00", paymentMethods: [],
          counts: { sales: 0, returns: 0, cancelled: 0, pending: 0 }, users: []
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    try {
      render(<SalesActivityPanel app={app} mode="daily" locale="es" username="admin" token="token" terminalContext={terminalContext} request={request} />);
      await screen.findByText("EMPRESA");
      fireEvent.change(screen.getByLabelText("Fecha de consulta"), { target: { value: "2026-01-05" } });
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        "/sales-activity/daily?date=2026-01-05", { token: "token" }
      ));

      fireEvent.keyDown(window, { key: "F6" });
      await waitFor(() => expect(fetchSpy).toHaveBeenCalledWith(
        expect.stringContaining("/sales-activity/daily/excel?date=2026-01-05"),
        { headers: { Authorization: "Bearer token" } }
      ));
      await waitFor(() => expect(saveFile).toHaveBeenCalledTimes(1));
      expect(saveFile.mock.calls[0]?.[0]).toEqual(expect.objectContaining({
        fileName: "Ventas_050126.xlsx", formattedWorkbook: true
      }));

      fireEvent.keyDown(window, { key: "F7" });
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        "/sales-activity/daily/render?date=2026-01-05&format=A4",
        { token: "token" }
      ));
      await waitFor(() => expect(saveFile).toHaveBeenCalledTimes(2));
      expect(saveFile.mock.calls[1]?.[0]).toEqual(expect.objectContaining({
        fileName: "Ventas_050126.pdf", formattedWorkbook: false
      }));
    } finally {
      fetchSpy.mockRestore();
      Object.defineProperty(window, "tpvDesktop", { configurable: true, writable: true, value: previousDesktop });
    }
  });

  it.each([
    ["venta", "2026-08-16", "Documentos_de_ventas_160826"],
    ["gestion", "2026-08-16", "Documentos_de_ventas_160826"],
    ["venta", "2026-08-05", "Documentos_de_ventas_050826-160826"],
    ["gestion", "2026-08-05", "Documentos_de_ventas_050826-160826"]
  ] as const)("names document exports in %s from %s using the selected dates", async (app, from, fileName) => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(async () =>
      new Response(new Uint8Array([1, 2, 3]), { status: 200 })
    );
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/render")) {
        return Promise.resolve({ renderedPdf: { contentType: "application/pdf", base64: window.btoa("pdf") } });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16"
        });
      }
      return Promise.resolve([]);
    });

    try {
      render(<SalesActivityPanel app={app} mode="documents" locale="es" username="admin" token="token" terminalContext={terminalContext} request={request} />);
      await screen.findByRole("button", { name: "Excel" });
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        expect.stringMatching(/^\/sales-activity\/documents\/by-day\?/), { token: "token" }
      ));
      fireEvent.change(screen.getByLabelText("Desde"), { target: { value: from } });
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        expect.stringContaining(`dateFrom=${from}&dateTo=2026-08-16`), { token: "token" }
      ));
      await waitFor(() => expect(screen.getByRole("button", { name: "Excel" })).toBeEnabled());
      fireEvent.keyDown(window, { key: "F6" });
      await waitFor(() => expect(previewExport).toHaveBeenCalledWith(expect.objectContaining({
        fileName: `${fileName}.xlsx`, formattedWorkbook: true
      })));
      await waitFor(() => expect(screen.getByRole("button", { name: "PDF" })).toBeEnabled());
      fireEvent.keyDown(window, { key: "F7" });
      await waitFor(() => expect(previewExport).toHaveBeenCalledWith(expect.objectContaining({
        fileName: `${fileName}.pdf`, formattedWorkbook: false
      })));
    } finally {
      fetchSpy.mockRestore();
    }
  });

  it.each([
    ["venta", "salesReport.tickets", "2026-08-16", "Tickets_160826-160826"],
    ["gestion", "salesReport.tickets", "2026-08-16", "Tickets_160826-160826"],
    ["venta", "salesReport.tickets", "2026-08-05", "Tickets_050826-160826"],
    ["gestion", "salesReport.tickets", "2026-08-05", "Tickets_050826-160826"],
    ["venta", "salesReport.invoices", "2026-08-16", "Facturas_160826-160826"],
    ["gestion", "salesReport.invoices", "2026-08-16", "Facturas_160826-160826"],
    ["venta", "salesReport.invoices", "2026-08-05", "Facturas_050826-160826"],
    ["gestion", "salesReport.invoices", "2026-08-05", "Facturas_050826-160826"],
    ["venta", "salesReport.deliveryNotes", "2026-08-16", "Albaranes_160826-160826"],
    ["gestion", "salesReport.deliveryNotes", "2026-08-16", "Albaranes_160826-160826"],
    ["venta", "salesReport.deliveryNotes", "2026-08-05", "Albaranes_050826-160826"],
    ["gestion", "salesReport.deliveryNotes", "2026-08-05", "Albaranes_050826-160826"],
    ["venta", "salesReport.inputInvoices", "2026-08-16", "Facturas_de_compra_160826-160826"],
    ["gestion", "salesReport.inputInvoices", "2026-08-16", "Facturas_de_compra_160826-160826"],
    ["venta", "salesReport.inputInvoices", "2026-08-05", "Facturas_de_compra_050826-160826"],
    ["gestion", "salesReport.inputInvoices", "2026-08-05", "Facturas_de_compra_050826-160826"],
    ["venta", "salesReport.inputDeliveryNotes", "2026-08-16", "Albaranes_de_compra_160826-160826"],
    ["gestion", "salesReport.inputDeliveryNotes", "2026-08-16", "Albaranes_de_compra_160826-160826"],
    ["venta", "salesReport.inputDeliveryNotes", "2026-08-05", "Albaranes_de_compra_050826-160826"],
    ["gestion", "salesReport.inputDeliveryNotes", "2026-08-05", "Albaranes_de_compra_050826-160826"]
  ] as const)("previews the formatted workbook and PDF in %s for %s from %s", async (app, reportKey, from, fileName) => {
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockImplementation(async () =>
      new Response(new Uint8Array([1, 2, 3]), { status: 200 })
    );
    const request = vi.fn().mockImplementation((path: string) => {
      if (path.startsWith("/document-reports/date-options")) {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path === "/warehouses") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    try {
      render(<SalesReportScreen app={app} locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} initialReport={reportKey} onBack={vi.fn()} onLocaleChange={vi.fn()} />);
      await waitFor(() => expect(screen.getByLabelText("Desde")).toHaveValue("2026-08-16"));
      fireEvent.change(screen.getByLabelText("Desde"), { target: { value: from } });
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        expect.stringContaining(`dateFrom=${from}&dateTo=2026-08-16`), expect.objectContaining({ token: "token" })
      ));
      fireEvent.keyDown(window, { key: "F6" });
      await waitFor(() => expect(previewExport).toHaveBeenCalledWith(expect.objectContaining({
        fileName: `${fileName}.xlsx`, formattedWorkbook: true
      })));
      const excelCall = fetchSpy.mock.calls.find(([url]) => String(url).endsWith("/sales-reports/export"));
      const excelRequest = JSON.parse(excelCall?.[1]?.body as string);
      expect(excelRequest.reportKey).toBe(reportKey);
      expect(excelRequest.filters).toEqual(expect.objectContaining({ dateFrom: from, dateTo: "2026-08-16" }));
      const party = isPurchaseDocumentReport(reportKey) ? "supplier" : "customer";
      expect(excelRequest.columns).toEqual(expect.arrayContaining([
        expect.objectContaining({ key: party }),
        expect.objectContaining({ key: `${party}Name` }),
        expect.objectContaining({ key: "total" })
      ]));
      await waitFor(() => expect(screen.getByRole("button", { name: "PDF" })).toBeEnabled());
      fireEvent.keyDown(window, { key: "F7" });
      await waitFor(() => expect(previewExport).toHaveBeenCalledWith(expect.objectContaining({
        fileName: `${fileName}.pdf`, formattedWorkbook: false
      })));
      const pdfCall = fetchSpy.mock.calls.find(([url]) => String(url).endsWith("/sales-reports/export-pdf"));
      const pdfRequest = JSON.parse(pdfCall?.[1]?.body as string);
      expect(pdfRequest.reportKey).toBe(excelRequest.reportKey);
      expect(pdfRequest.filters).toEqual(excelRequest.filters);
      expect(pdfRequest.search).toBe(excelRequest.search);
      expect(pdfRequest.columns.map((column: { key: string }) => column.key))
        .toEqual(excelRequest.columns.filter((column: { key: string }) => column.key !== "customerName").map((column: { key: string }) => column.key));
    } finally {
      fetchSpy.mockRestore();
    }
  });

  it("prints directly on the ticket printer with F5 using the selected document visualization", async () => {
    const printTicket = vi.fn().mockResolvedValue({ ok: true });
    const previousDesktop = window.tpvDesktop;
    Object.defineProperty(window, "tpvDesktop", {
      configurable: true,
      writable: true,
      value: {
        hardware: {
          getHardwareConfig: vi.fn().mockResolvedValue(defaultHardwareConfig),
          printTicket
        }
      }
    });
    const request = vi.fn().mockImplementation((path: string) => {
      if (path.includes("/sales-activity/documents/render")) {
        return Promise.resolve({
          renderedPdf: { contentType: "application/pdf", base64: window.btoa("pdf") },
          renderedImage: { contentType: "image/png", base64: window.btoa("png") }
        });
      }
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "15.50", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    try {
      render(<SalesReportScreen app="venta" locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} initialReport="salesReport.salesDocuments" onBack={vi.fn()} onLocaleChange={vi.fn()} />);
      fireEvent.click(await screen.findByRole("button", { name: "Por documento" }));
      await waitFor(() => expect(request).toHaveBeenCalledWith(
        expect.stringMatching(/^\/sales-activity\/documents\?dateFrom=.*&dateTo=.*&limit=250$/),
        { token: "token" }
      ));
      const preview = document.createElement("dialog");
      preview.className = "export-preview-dialog"; preview.setAttribute("open", ""); document.body.append(preview);
      fireEvent.keyDown(window, { key: "F5" });
      expect(request).not.toHaveBeenCalledWith(expect.stringContaining("/sales-activity/documents/render"), expect.anything());
      expect(printTicket).not.toHaveBeenCalled();
      preview.remove();
      fireEvent.keyDown(window, { key: "F5" });

      await waitFor(() => expect(request).toHaveBeenCalledWith(
        expect.stringMatching(/\/sales-activity\/documents\/render\?.*grouping=DOCUMENT.*format=TICKET_80/),
        { token: "token" }
      ));
      await waitFor(() => expect(printTicket).toHaveBeenCalledTimes(1));
      expect(printTicket).toHaveBeenCalledWith(
        expect.objectContaining({ requireRenderedDocument: true, total: 15.5 }),
        expect.objectContaining({
          documentPrintRoutes: expect.arrayContaining([
            expect.objectContaining({ documentType: "TICKET", printerTarget: "TICKET_PRINTER", paperSize: "TICKET_80" })
          ])
        })
      );
    } finally {
      Object.defineProperty(window, "tpvDesktop", { configurable: true, writable: true, value: previousDesktop });
    }
  });

  it("sorts sales documents from the header arrows without exposing a Columns button", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/sales-activity/filter-options") {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-08-16" });
      }
      if (path.startsWith("/sales-activity/documents/by-day")) {
        return Promise.resolve({
          items: [], nextCursor: null, hasMore: false, ticketCount: 0, invoiceCount: 0,
          total: "0.00", dateFrom: "2026-08-16", dateTo: "2026-08-16"
        });
      }
      if (path.startsWith("/sales-activity/documents")) {
        return Promise.resolve({
          items: [{
            id: "document-1", date: "2026-08-16", occurredAt: "2026-08-16T10:15:00Z",
            ticketNumber: "T-001", invoiceNumber: "", userName: "ANA",
            paymentMethods: ["EFECTIVO"], kind: "SALE", status: "CONFIRMADO", total: "25.00"
          }, {
            id: "document-2", date: "2026-08-16", occurredAt: "2026-08-16T11:15:00Z",
            ticketNumber: "T-002", invoiceNumber: "", userName: "BRUNO",
            paymentMethods: ["TARJETA"], kind: "SALE", status: "CONFIRMADO", total: "75.00"
          }],
          nextCursor: null, hasMore: false, ticketCount: 2, invoiceCount: 0,
          total: "100.00", dateFrom: "2026-08-16", dateTo: "2026-08-16", currentDate: "2026-08-16"
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    const { container } = render(<SalesReportScreen app="venta" locale="es" session={{ ...session, accessToken: "token" }} terminalContext={terminalContext} request={request} initialReport="salesReport.salesDocuments" onBack={vi.fn()} onLocaleChange={vi.fn()} />);

    fireEvent.click(await screen.findByRole("button", { name: "Por documento" }));
    expect(await screen.findByRole("button", { name: "Modificar ancho Número de ticket" })).toBeVisible();
    expect(screen.queryByRole("button", { name: "Columnas" })).not.toBeInTheDocument();
    const totalSort = screen.getByRole("button", { name: "Total Ordenar" });
    expect(totalSort).toHaveAttribute("data-sort-direction", "none");

    fireEvent.click(totalSort);
    expect(totalSort).toHaveAttribute("data-sort-direction", "asc");
    expect(container.querySelector(".sales-documents-table tbody tr:first-child")).toHaveTextContent("25,00");

    fireEvent.click(totalSort);
    expect(totalSort).toHaveAttribute("data-sort-direction", "desc");
    expect(container.querySelector(".sales-documents-table tbody tr:first-child")).toHaveTextContent("75,00");
  });

  it("keeps reports read-only and leaves document creation to operational modules", () => {
    const html = renderToStaticMarkup(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ username: "product", displayName: "PRODUCTO", permissions: ["GESTION_PRODUCTO"] }}
        terminalContext={terminalContext}
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(html).toContain("Entrada factura");
    expect(html).not.toContain("Crear documento de compra");
    expect(html).not.toContain("Crear documento");
    expect(html).not.toContain("Entrada almacén");
  });

  it("shows warehouse report load failures and retries instead of silently rendering an empty report", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path.startsWith("/document-reports/date-options")) {
        const today = new Date();
        const date = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
        return Promise.resolve({ earliestDate: date, currentDate: date });
      }
      if (path === "/tickets") {
        return Promise.resolve([]);
      }
      if (path.startsWith("/warehouse-outputs")) {
        return Promise.reject(new Error("almacén no disponible"));
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ username: "warehouse", displayName: "ALMACÉN", permissions: ["GESTION_ALMACEN"], accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.warehouseOutputs"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    expect(await screen.findByRole("alert")).toHaveTextContent("No se pudieron cargar los datos del informe.");
    fireEvent.click(screen.getByRole("button", { name: "Reintentar" }));
    await waitFor(() => {
      expect(request.mock.calls.filter(([path]) => String(path).startsWith("/warehouse-outputs"))).toHaveLength(2);
    });
  });

  it("loads warehouse order for purchase reports without blocking them when catalogue access fails", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/warehouses") return Promise.reject(new Error("sin permiso de almacenes"));
      if (path.startsWith("/document-reports/date-options")) {
        return Promise.resolve({ earliestDate: "2026-01-01", currentDate: "2026-10-08" });
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    render(<SalesReportScreen
      app="venta"
      locale="es"
      session={{ ...session, permissions: ["ADMIN"], accessToken: "token" }}
      terminalContext={terminalContext}
      request={request}
      initialReport="salesReport.inputInvoices"
      onBack={vi.fn()}
      onLocaleChange={vi.fn()}
    />);

    await waitFor(() => expect(request).toHaveBeenCalledWith("/warehouses", { token: "token" }));
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
  });

  it("exposes direct F5/F6/F7 actions and disables F5 without a selected document", async () => {
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/tickets") return Promise.resolve([]);
      if (path.startsWith("/warehouse-outputs")) return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{
          username: "warehouse",
          displayName: "ALMACÉN",
          permissions: ["GESTION_ALMACEN"],
          accessToken: "token"
        }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.warehouseOutputs"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    await screen.findByRole("heading", { name: "Salida almacén" });
    expect(screen.getByRole("button", { name: "Imprimir" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Excel" })).toHaveAttribute("aria-keyshortcuts", "F6");
    expect(screen.getByRole("button", { name: "PDF" })).toHaveAttribute("aria-keyshortcuts", "F7");
    expect(screen.queryByText("F5: selecciona una fila · F6/F7: líneas visibles")).not.toBeInTheDocument();
  });

  it("selects and focuses the first warehouse row without opening its lines until double click", async () => {
    const now = new Date();
    const today = [
      now.getFullYear(),
      String(now.getMonth() + 1).padStart(2, "0"),
      String(now.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/warehouses") {
        return Promise.resolve([{ id: "warehouse-1", name: "GENERAL" }]);
      }
      if (path.startsWith("/document-reports/warehouse-inputs")) {
        return Promise.resolve({
          items: [{ document: {
            id: "input-1",
            number: "ENT-NO-SELECT",
            date: today,
            warehouseId: "warehouse-1",
            origin: "PRUEBA",
            lines: [{
              productId: "P-INPUT",
              productCode: "CAF-001",
              productName: "Café de prueba",
              quantity: 1,
              purchaseUnitPrice: 4.2,
              purchaseTotal: 4.2
            }]
          }, warehouseName: "GENERAL", supplierCode: null, supplierName: null }],
          nextCursor: null,
          hasMore: false
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{
          username: "warehouse",
          displayName: "ALMACÉN",
          permissions: ["GESTION_ALMACEN"],
          accessToken: "token"
        }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.inputWarehouse"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    const row = (await screen.findByText("ENT-NO-SELECT")).closest("tr");
    const reconciliation = screen.getByRole("region", { name: "Conciliación de almacén" });
    expect(within(reconciliation).getByText("Unidades de entrada").parentElement).toHaveTextContent("1");
    expect(within(reconciliation).getByText("Unidades de salida").parentElement).toHaveTextContent("No disponible");
    expect(within(reconciliation).getByText("Balance de unidades").parentElement).toHaveTextContent("No disponible");
    await waitFor(() => expect(row).toHaveFocus());
    expect(row).toHaveClass("selected");
    expect(row).toHaveAttribute("aria-selected", "true");
    expect(screen.queryByRole("dialog", { name: "ENT-NO-SELECT" })).not.toBeInTheDocument();
    expect(request).not.toHaveBeenCalledWith(expect.stringMatching(/^\/documents\//), expect.anything());
    fireEvent.doubleClick(row!);
    expect(await screen.findByRole("heading", { name: "ENT-NO-SELECT" })).toBeVisible();
    expect(await screen.findByText("CAF-001")).toBeVisible();
    expect(screen.getByText("Café de prueba")).toBeVisible();
    expect(screen.queryByText("P-INPUT")).not.toBeInTheDocument();
    expect(screen.queryByText("input-1")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Exportar Excel" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Imprimir copia" })).toBeVisible();
    expect(request).not.toHaveBeenCalledWith(expect.stringMatching(/^\/documents\//), expect.anything());
  });

  it("shows readable product data and copy actions for warehouse outputs", async () => {
    const now = new Date();
    const today = [
      now.getFullYear(),
      String(now.getMonth() + 1).padStart(2, "0"),
      String(now.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/warehouses") {
        return Promise.resolve([{ id: "warehouse-1", name: "GENERAL" }]);
      }
      if (path.startsWith("/warehouse-outputs")) {
        return Promise.resolve({
          items: [{
            id: "output-1",
            number: "SAL-READABLE",
            date: today,
            warehouseId: "warehouse-1",
            destination: "CONSUMO INTERNO",
            lines: [{
              productId: "P-OUTPUT",
              productCode: "AGUA-001",
              productName: "Agua mineral",
              quantity: 2,
              saleUnitPrice: 5,
              saleTotal: 10
            }]
          }],
          nextCursor: null,
          hasMore: false
        });
      }
      if (path === "/tickets") return Promise.resolve([]);
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{
          username: "warehouse",
          displayName: "ALMACÉN",
          permissions: ["GESTION_ALMACEN"],
          accessToken: "token"
        }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.warehouseOutputs"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    const row = (await screen.findByText("SAL-READABLE")).closest("tr");
    fireEvent.doubleClick(row!);

    expect(await screen.findByRole("heading", { name: "SAL-READABLE" })).toBeVisible();
    expect(await screen.findByText("AGUA-001")).toBeVisible();
    expect(screen.getByText("Agua mineral")).toBeVisible();
    expect(screen.queryByText("P-OUTPUT")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Exportar Excel" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Imprimir copia" })).toBeVisible();
  });

  it("opens the document contents by double-clicking a delivery-note row", async () => {
    const today = new Date();
    const todayIso = [
      today.getFullYear(),
      String(today.getMonth() + 1).padStart(2, "0"),
      String(today.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/tickets" || path === "/warehouses") return Promise.resolve([]);
      if (path.startsWith("/document-reports/delivery-notes")) {
        return Promise.resolve({
          items: [{
            id: "delivery-1",
            tipo: "ALBARAN_VENTA",
            estado: "CONFIRMADO",
            numero: "AV-001",
            fecha: todayIso,
            clienteCodigo: "C-001",
            total: "60.50"
          }],
          nextCursor: null,
          hasMore: false
        });
      }
      if (path === "/documents/delivery-1/detail") {
        return Promise.resolve({
          id: "delivery-1",
          type: "ALBARAN_VENTA",
          status: "CONFIRMADO",
          number: "AV-001",
          date: todayIso,
          base: "50.00",
          tax: "10.50",
          discount: "0.00",
          total: "60.50",
          lines: [{
            id: "line-1",
            position: 1,
            code: "P-001",
            name: "Producto del albarán",
            serialNumbers: ["SN-123"],
            quantity: "2.000",
            unitPrice: "25.00",
            discount: "0.00",
            taxRegime: "IVA",
            taxPercentage: "21.00",
            total: "60.50"
          }]
        });
      }
      if (path === "/documents/delivery-1/print-copy") {
        return Promise.resolve({
          documentType: "ALBARAN_VENTA",
          documentNumber: "AV-001",
          issueDate: todayIso,
          lines: [{ name: "Producto del albarán", quantity: 2, unitPrice: 25, total: 60.5 }],
          baseTotal: 50,
          taxTotal: 10.5,
          total: 60.5,
          renderedPdf: { contentType: "application/pdf", base64: window.btoa("jasper-pdf") }
        });
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    const previewWindow = {
      opener: window,
      location: { replace: vi.fn() },
      document: { open: vi.fn(), write: vi.fn(), close: vi.fn() },
      setTimeout: vi.fn((callback: () => void) => callback()),
      focus: vi.fn(),
      print: vi.fn(),
      close: vi.fn()
    };
    vi.spyOn(window, "open").mockReturnValue(previewWindow as unknown as Window);
    const createObjectUrl = vi.spyOn(URL, "createObjectURL").mockReturnValue("blob:jasper-copy");

    const { container } = render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.deliveryNotes"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    const row = (await screen.findByText("AV-001")).closest("tr");
    expect(container.querySelector('th[data-column-key="total"]')).toHaveClass("report-column-numeric");
    expect(container.querySelector('td[data-column-key="total"]')).toHaveClass("report-column-numeric");
    fireEvent.doubleClick(row!);

    expect(await screen.findByRole("heading", { name: "AV-001" })).toBeVisible();
    expect(await screen.findByText("Producto del albarán")).toBeVisible();
    expect(request).toHaveBeenCalledWith("/documents/delivery-1/detail", { token: "token" });
    expect(screen.getByText("S/N: SN-123")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Imprimir copia" }));
    await waitFor(() => expect(request).toHaveBeenCalledWith("/documents/delivery-1/print-copy", { token: "token" }));
    expect(createObjectUrl).toHaveBeenCalledWith(expect.objectContaining({ type: "application/pdf" }));
    expect(previewWindow.location.replace).toHaveBeenCalledWith("blob:jasper-copy");
    expect(previewWindow.document.write).not.toHaveBeenCalled();
    expect(previewWindow.print).not.toHaveBeenCalled();

    const saveFile = vi.mocked(previewExport);
    Object.defineProperty(window, "tpvDesktop", {
      configurable: true,
      value: { reports: { saveFile } }
    });
    const fetchSpy = vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response(new Uint8Array([1, 2, 3]), { status: 200 })
    );
    fireEvent.click(screen.getByRole("button", { name: "Exportar Excel" }));
    await waitFor(() => expect(fetchSpy).toHaveBeenCalledWith(
      expect.stringContaining("/excel/documents/delivery-1/export"),
      { headers: { Authorization: "Bearer token" } }
    ));
    await waitFor(() => expect(saveFile).toHaveBeenCalledWith(expect.objectContaining({
      fileName: "AV-001.xlsx"
    })));
    fetchSpy.mockRestore();
    createObjectUrl.mockRestore();
    Reflect.deleteProperty(window, "tpvDesktop");
  });

  it("prints a cancelled ticket using its Jasper cancellation receipt", async () => {
    const today = new Date();
    const todayIso = [
      today.getFullYear(),
      String(today.getMonth() + 1).padStart(2, "0"),
      String(today.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/warehouses") return Promise.resolve([]);
      if (path.startsWith("/document-reports/tickets")) {
        return Promise.resolve({ items: [{
          id: "cancelled-ticket-1",
          tipo: "TICKET",
          estado: "ANULADO",
          numero: "T-CANCELLED",
          numTicket: "T-CANCELLED",
          fecha: todayIso,
          confirmadoEn: `${todayIso}T10:00:00Z`,
          total: "6.05",
          effectiveTotal: "0.00",
          lifecycleStatus: "CANCELLED",
          payments: [{ method: "EFECTIVO", amount: "6.05" }]
        }], nextCursor: null, hasMore: false });
      }
      if (path === "/documents/cancelled-ticket-1/detail") {
        return Promise.resolve({
          id: "cancelled-ticket-1",
          type: "TICKET",
          status: "ANULADO",
          number: "T-CANCELLED",
          date: todayIso,
          base: "5.00",
          tax: "1.05",
          discount: "0.00",
          total: "6.05",
          lines: [{
            id: "line-1",
            position: 1,
            code: "P-001",
            name: "Producto anulado",
            quantity: "1.000",
            unitPrice: "5.00",
            discount: "0.00",
            taxRegime: "IVA",
            taxPercentage: "21.00",
            total: "6.05"
          }]
        });
      }
      if (path === "/tickets/cancelled-ticket-1/cancellation-receipt") {
        return Promise.resolve({
          operationId: "operation-1",
          originalTicketNumber: "T-CANCELLED",
          originalIssuedAt: `${todayIso}T10:00:00Z`,
          cancelledAt: `${todayIso}T10:05:00Z`,
          total: "6.05",
          reason: "Error de cobro",
          operatorUsername: "ADMIN",
          authorizerUsername: "ADMIN",
          delegated: false,
          payments: [{ method: "EFECTIVO", amount: "6.05" }],
          renderedPdf: { contentType: "application/pdf", base64: window.btoa("cancellation-pdf") },
          ticketRenderedImage: { contentType: "image/png", base64: window.btoa("cancellation-png") }
        });
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    const previewWindow = {
      opener: window,
      location: { replace: vi.fn() },
      document: { open: vi.fn(), write: vi.fn(), close: vi.fn() },
      setTimeout: vi.fn((callback: () => void) => callback()),
      focus: vi.fn(),
      print: vi.fn(),
      close: vi.fn()
    };
    vi.spyOn(window, "open").mockReturnValue(previewWindow as unknown as Window);
    const createObjectUrl = vi.spyOn(URL, "createObjectURL")
      .mockReturnValue("blob:cancellation-receipt");

    const { container } = render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.tickets"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    await waitFor(() => expect(request).toHaveBeenCalledWith(
      expect.stringMatching(/^\/document-reports\/tickets\?limit=500&dateFrom=\d{4}-\d{2}-\d{2}&dateTo=\d{4}-\d{2}-\d{2}$/),
      { token: "token" }
    ));
    await waitFor(() => expect(screen.getAllByText("Líneas visibles: 1")).not.toHaveLength(0));
    const cancelledTicketRow = container.querySelector<HTMLTableRowElement>(
      'table[data-report-key="salesReport.tickets"] tbody tr'
    );
    expect(cancelledTicketRow).not.toBeNull();
    fireEvent.click(cancelledTicketRow!);
    const printSelectedButton = screen.getByRole("button", { name: "Imprimir" });
    expect(printSelectedButton).toBeEnabled();
    const preview = document.createElement("dialog");
    preview.className = "export-preview-dialog"; preview.setAttribute("open", ""); document.body.append(preview);
    fireEvent.keyDown(window, { key: "F5" });
    expect(request).not.toHaveBeenCalledWith("/tickets/cancelled-ticket-1/cancellation-receipt", expect.anything());
    preview.remove();
    fireEvent.click(printSelectedButton);

    await waitFor(() => expect(request).toHaveBeenCalledWith(
      "/tickets/cancelled-ticket-1/cancellation-receipt",
      { token: "token" }
    ));
    expect(createObjectUrl).toHaveBeenCalledWith(expect.objectContaining({ type: "application/pdf" }));
    expect(previewWindow.location.replace).toHaveBeenCalledWith("blob:cancellation-receipt");
    expect(request).not.toHaveBeenCalledWith("/tickets/cancelled-ticket-1/print", expect.anything());
    createObjectUrl.mockRestore();
  });

  it("normalizes payment methods in the cancelled-ticket hardware fallback", async () => {
    const today = new Date();
    const todayIso = [
      today.getFullYear(),
      String(today.getMonth() + 1).padStart(2, "0"),
      String(today.getDate()).padStart(2, "0")
    ].join("-");
    const printTicket = vi.fn().mockResolvedValue({ ok: true });
    const previousDesktop = window.tpvDesktop;
    Object.defineProperty(window, "tpvDesktop", {
      configurable: true,
      writable: true,
      value: { hardware: { printTicket } }
    });
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/warehouses") return Promise.resolve([]);
      if (path.startsWith("/document-reports/tickets")) {
        return Promise.resolve({ items: [{
          id: "cancelled-ticket-fallback",
          tipo: "TICKET",
          estado: "ANULADO",
          numero: "T-CANCELLED-FALLBACK",
          numTicket: "T-CANCELLED-FALLBACK",
          fecha: todayIso,
          confirmadoEn: `${todayIso}T10:00:00Z`,
          total: "6.05",
          effectiveTotal: "0.00",
          lifecycleStatus: "CANCELLED",
          payments: []
        }], nextCursor: null, hasMore: false });
      }
      if (path === "/documents/cancelled-ticket-fallback/detail") {
        return Promise.resolve({
          id: "cancelled-ticket-fallback",
          type: "TICKET",
          status: "ANULADO",
          number: "T-CANCELLED-FALLBACK",
          date: todayIso,
          base: "5.00",
          tax: "1.05",
          discount: "0.00",
          total: "6.05",
          lines: []
        });
      }
      if (path === "/tickets/cancelled-ticket-fallback/cancellation-receipt") {
        return Promise.resolve({
          operationId: "operation-fallback",
          originalTicketNumber: "T-CANCELLED-FALLBACK",
          originalIssuedAt: `${todayIso}T10:00:00Z`,
          cancelledAt: `${todayIso}T10:05:00Z`,
          total: "6.05",
          reason: "Error de cobro",
          operatorUsername: "ADMIN",
          authorizerUsername: "ADMIN",
          delegated: false,
          payments: [
            { method: "CREDITO_DEVOLUCION", amount: "4.00" },
            { method: "TARJETA", amount: "2.05" }
          ]
        });
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });

    try {
      const { container } = render(
        <SalesReportScreen
          app="venta"
          locale="es"
          session={{ ...session, accessToken: "token" }}
          terminalContext={terminalContext}
          request={request}
          initialReport="salesReport.tickets"
          onBack={vi.fn()}
          onLocaleChange={vi.fn()}
        />
      );

      await waitFor(() => expect(screen.getAllByText("Líneas visibles: 1")).not.toHaveLength(0));
      const row = container.querySelector<HTMLTableRowElement>(
        'table[data-report-key="salesReport.tickets"] tbody tr'
      );
      expect(row).not.toBeNull();
      fireEvent.click(row!);
      const printSelectedButton = screen.getByRole("button", { name: "Imprimir" });
      await waitFor(() => expect(printSelectedButton).toBeEnabled());
      fireEvent.click(printSelectedButton);

      await waitFor(() => expect(printTicket).toHaveBeenCalledOnce());
      expect(printTicket).toHaveBeenCalledWith(expect.objectContaining({
        layout: "CANCELLATION_RECEIPT",
        payments: [
          { method: "CREDITO DEVOLUCION", amount: 4, reference: undefined },
          { method: "TARJETA", amount: 2.05, reference: undefined }
        ]
      }));
    } finally {
      if (previousDesktop === undefined) {
        Reflect.deleteProperty(window, "tpvDesktop");
      } else {
        Object.defineProperty(window, "tpvDesktop", {
          configurable: true,
          writable: true,
          value: previousDesktop
        });
      }
    }
  });

  it("opens the original ticket from an invoice converted from that ticket", async () => {
    const today = new Date();
    const todayIso = [
      today.getFullYear(),
      String(today.getMonth() + 1).padStart(2, "0"),
      String(today.getDate()).padStart(2, "0")
    ].join("-");
    const request = vi.fn().mockImplementation((path: string) => {
      if (path === "/tickets" || path === "/warehouses") return Promise.resolve([]);
      if (path.startsWith("/document-reports/invoices")) {
        return Promise.resolve({
          items: [{
            id: "invoice-1",
            tipo: "FACTURA_VENTA",
            estado: "PAGADO",
            numero: "FV-001",
            fecha: todayIso,
            clienteCodigo: "C-001",
            total: "60.50",
            pendiente: "0.00"
          }],
          nextCursor: null,
          hasMore: false
        });
      }
      if (path === "/documents/invoice-1/detail") {
        return Promise.resolve({
          id: "invoice-1",
          type: "FACTURA_VENTA",
          status: "PAGADO",
          number: "FV-001",
          date: todayIso,
          base: "50.00",
          tax: "10.50",
          discount: "0.00",
          total: "60.50",
          originTicket: { id: "ticket-1", number: "T-001" },
          lines: []
        });
      }
      if (path === "/documents/ticket-1/detail") {
        return Promise.resolve({
          id: "ticket-1",
          type: "TICKET",
          status: "PAGADO",
          number: "T-001",
          date: todayIso,
          base: "50.00",
          tax: "10.50",
          discount: "0.00",
          total: "60.50",
          originTicket: null,
          lines: [{
            id: "ticket-line-1",
            position: 1,
            code: "P-001",
            name: "Producto del ticket original",
            quantity: "1.000",
            unitPrice: "50.00",
            discount: "0.00",
            taxRegime: "IVA",
            taxPercentage: "21.00",
            total: "60.50"
          }]
        });
      }
      if (path === "/tickets/ticket-1/print-set") {
        return Promise.resolve({
          printTicket: {
          documentId: "ticket-1",
          documentNumber: "T-001",
          issuedAt: `${todayIso}T12:00:00Z`,
          lines: [{ name: "Producto del ticket original", quantity: 1, price: 50, total: 60.5 }],
          payments: [{ method: "EFECTIVO", amount: 60.5 }],
          baseTotal: 50,
          taxTotal: 10.5,
          total: 60.5,
          ticketRenderedPdf: {
            contentType: "application/pdf",
            base64: "JVBERi0xLjc="
          },
          ticketRenderedImage: {
            contentType: "image/png",
            base64: "cHJpbWFyeQ=="
          }
          },
          additionalPrintTickets: [{
            documentId: "rectification-1",
            documentNumber: "R-001",
            issuedAt: `${todayIso}T11:59:00Z`,
            lines: [{ name: "Producto devuelto", quantity: -1, price: 50, total: -60.5 }],
            payments: [],
            total: -60.5,
            ticketRenderedImage: {
              contentType: "image/png",
              base64: "cmVmdW5k"
            }
          }],
          nonFiscalSummary: {
            documentId: "summary-1",
            documentNumber: "CAMBIO-001",
            issuedAt: `${todayIso}T12:00:00Z`,
            lines: [],
            payments: [],
            total: 0,
            nonFiscalSummary: true
          }
        });
      }
      return Promise.resolve({ items: [], nextCursor: null, hasMore: false });
    });
    const previewWindow = {
      opener: window,
      location: { replace: vi.fn() },
      document: { open: vi.fn(), write: vi.fn(), close: vi.fn() },
      setTimeout: vi.fn((callback: () => void) => callback()),
      focus: vi.fn(),
      print: vi.fn(),
      close: vi.fn()
    };
    vi.spyOn(window, "open").mockReturnValue(previewWindow as unknown as Window);
    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={{ ...session, accessToken: "token" }}
        terminalContext={terminalContext}
        request={request}
        initialReport="salesReport.invoices"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    fireEvent.doubleClick((await screen.findByText("FV-001")).closest("tr")!);
    fireEvent.click(await screen.findByRole("button", { name: "Ver ticket original" }));

    expect(await screen.findByRole("heading", { name: "T-001" })).toBeVisible();
    expect(await screen.findByText("Producto del ticket original")).toBeVisible();
    expect(request).toHaveBeenCalledWith("/documents/ticket-1/detail", { token: "token" });
    expect(screen.queryByRole("button", { name: "Ver ticket original" })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Imprimir copia" }));
    await waitFor(() => expect(request).toHaveBeenCalledWith(
      "/tickets/ticket-1/print-set",
      { token: "token" }
    ));
    expect(previewWindow.document.write).toHaveBeenCalledWith(
      expect.stringMatching(/cmVmdW5k[\s\S]*cHJpbWFyeQ==/)
    );
    expect(previewWindow.document.write).not.toHaveBeenCalledWith(
      expect.stringContaining("CAMBIO-001")
    );
    expect(previewWindow.print).toHaveBeenCalledTimes(1);
    expect(previewWindow.location.replace).not.toHaveBeenCalled();
  });

  it("collapses inline document filters with Escape and returns focus to the toggle", () => {
    render(
      <SalesReportScreen
        app="venta"
        locale="es"
        session={session}
        terminalContext={terminalContext}
        request={vi.fn()}
        initialReport="salesReport.tickets"
        onBack={vi.fn()}
        onLocaleChange={vi.fn()}
      />
    );

    fireEvent.click(screen.getByRole("button", { name: "Filtrar" }));
    const toggle = screen.getByRole("button", { name: "Filtrar" });
    const panel = document.getElementById(toggle.getAttribute("aria-controls")!)!;
    expect(panel).toBeVisible();
    expect(screen.queryByRole("dialog", { name: "Filtrar" })).not.toBeInTheDocument();
    fireEvent.keyDown(panel, { key: "Escape" });
    expect(panel).not.toBeVisible();
    expect(toggle).toHaveAttribute("aria-expanded", "false");
    expect(toggle).toHaveFocus();
  });

  it("builds V67-compatible report table definitions with sensible defaults", () => {
    expect(reportTableKey("salesReport.tickets")).toBe("reports.salesReport.tickets");
    expect(buildReportColumnDefinitions({
      availableAttributes: ["date", "customerName", "unknown", "total"],
      defaultVisibleAttributes: ["date", "total"],
      rows: [],
      totals: {}
    })).toEqual([
      { key: "date", defaultWidth: 112, minWidth: 120, defaultVisible: true },
      { key: "customerName", defaultWidth: 200, minWidth: 176, defaultVisible: false },
      { key: "unknown", defaultWidth: 144, minWidth: undefined, defaultVisible: false },
      { key: "total", defaultWidth: 112, minWidth: 120, defaultVisible: true }
    ]);
  });

  it("keeps total required and reorders visible columns from the headers", () => {
    const tableLayout = createTableLayoutController([
      { key: "total", width: 112, visible: false },
      { key: "date", width: 112, visible: true },
      { key: "time", width: 80, visible: false },
      { key: "customerName", width: 200, visible: true }
    ]);

    normalizeRequiredTotal(tableLayout);
    expect(tableLayout.layout.map((column) => column.key))
      .toEqual(["date", "time", "customerName", "total"]);
    expect(visibleTableColumns(tableLayout.layout).map((column) => column.key))
      .toEqual(["date", "customerName", "total"]);

    moveVisibleReportColumn(tableLayout, "date", 1);
    expect(visibleTableColumns(tableLayout.layout).map((column) => column.key))
      .toEqual(["customerName", "date", "total"]);
  });
});

vi.mock("../export/previewExport", () => ({ previewExport: vi.fn().mockResolvedValue({ downloaded: true, printed: false, canceled: false }) }));
beforeEach(() => vi.mocked(previewExport).mockClear());
