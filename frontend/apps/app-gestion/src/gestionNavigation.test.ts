import { describe, expect, it } from "vitest";
import { createTranslator, messages } from "@tpverp/app-common";
import type { UserSession } from "@tpverp/app-common";
import { visibleGestionModules } from "./gestionAccess";
import {
  findGestionNavigationDestination,
  gestionNavigationDestinationCount,
  gestionNavigationGroupCount,
  gestionNavigationGroups,
} from "./gestionNavigation";

describe("APP GESTIÓN navigation registry", () => {
  it("keeps the approved groups and registered destinations in order", () => {
    expect(gestionNavigationGroupCount).toBe(12);
    expect(gestionNavigationDestinationCount).toBe(52);
    expect(gestionNavigationGroups.map((group) => group.key)).toEqual([
      "overview", "control-alerts", "cash", "customer-documents", "supplier-documents",
      "migrated-history", "products", "warehouse", "third-parties", "fiscal", "security", "configuration",
    ]);
    expect(gestionNavigationGroups[9].destinations).toHaveLength(1);
    expect(gestionNavigationGroups[0].direct).toBe(true);
    expect(gestionNavigationGroups[1].direct).toBe(true);
    expect(gestionNavigationGroups[5].direct).toBe(true);
    expect(gestionNavigationGroups[9].direct).toBe(true);
    expect(gestionNavigationGroups[9].destinations[0].lock).toBe("FISCAL");
    expect(gestionNavigationGroups[10].destinations.map(item => item.key)).toEqual([
      "users", "roles", "terminals", "salesOperationSecurity", "backups", "serverTransfer"
    ]);
    expect(gestionNavigationGroups[4].destinations.map((item) => item.key)).toEqual([
      "stock.warehouse.purchaseDeliveryNotes", "stock.warehouse.purchaseInvoices",
      "stock.warehouse.goodsCheck",
    ]);
    expect(gestionNavigationGroups[7].destinations.slice(-2).map((item) => item.key)).toEqual([
      "stock.warehouse.input", "stock.warehouse.output",
    ]);
    expect(gestionNavigationGroups[7].destinations.some((item) => item.key === "stock.warehouse.replenishment" && item.labelKey === "replenishment.title")).toBe(true);
    expect(gestionNavigationGroups[11].destinations.map((item) => item.key)).toEqual([
      "paymentMethods", "taxes", "memberLoyaltySettings", "mailCommunications", "internalEan", "documentPrintSettings",
      "documentTemplates", "voucherSettings", "licenses", "productManagement", "customerManagement",
      "supplierManagement",
    ]);
    const destinationKeys = gestionNavigationGroups.flatMap((group) => group.destinations.map((item) => item.key));
    expect(destinationKeys.filter((key) => key === "promotions")).toHaveLength(1);
    expect(destinationKeys).not.toContain("stock.promotions");
    expect(new Set(gestionNavigationGroups.flatMap((group) => group.destinations.map((item) => item.key))).size)
      .toBe(gestionNavigationDestinationCount);
    expect(gestionNavigationGroups.every((group) => group.icon)).toBe(true);
    expect(gestionNavigationGroups.flatMap((group) => group.destinations).every((item) => item.icon)).toBe(true);
    const labelKeys = gestionNavigationGroups.flatMap((group) => [
      group.labelKey,
      ...group.destinations.map((item) => item.labelKey),
    ]);
    expect((["es", "en", "zh"] as const).flatMap((locale) =>
      labelKeys.filter((key) => messages[locale][key] === undefined).map((key) => `${locale}:${key}`)
    )).toEqual([]);
  });

  it("uses the approved Spanish names without changing the underlying screen titles", () => {
    const t = createTranslator("es");
    expect(gestionNavigationGroups.map((group) => t(group.labelKey))).toEqual([
      "Resumen", "Alertas de control", "Caja", "Documentos cliente", "Documentos proveedor",
      "Histórico migrado", "Productos", "Almacén", "Terceros", "Control fiscal", "Seguridad", "Configuración",
    ]);
    expect(gestionNavigationGroups[2].destinations.map((item) => t(item.labelKey))).toEqual([
      "Ventas diarias", "Efectivo en caja", "Actividad caja",
    ]);
    expect(gestionNavigationGroups[4].destinations.map((item) => t(item.labelKey))).toEqual([
      "Albaranes de entrada",
      "Facturas de entrada",
      "Comprobación de pedido",
    ]);
    expect(gestionNavigationGroups[7].destinations.map((item) => t(item.labelKey))).toContain("Pendiente de reposición");
    expect(gestionNavigationGroups[7].destinations.map((item) => t(item.labelKey)).slice(-4)).toEqual([
      "Ajustes de stock",
      "Hacer inventario",
      "Entrada de almac\u00e9n",
      "Salida de almac\u00e9n",
    ]);
  });

  it("offers migrated history only to existing authorized readers with localized labels", () => {
    const history = findGestionNavigationDestination("migrationHistory");
    expect(history).toMatchObject({ labelKey: "migrationHistory.eyebrow" });
    expect(gestionNavigationGroups[5].destinations).toEqual([history]);
    expect((['es', 'en', 'zh'] as const).map(locale => createTranslator(locale)(history!.labelKey)))
      .toEqual(["Histórico migrado", "Migrated history", "已迁移历史"]);
    const allowed = (permissions: UserSession["permissions"]) => visibleGestionModules({
      username: "qa", displayName: "QA", permissions,
    }).includes("gestion.migrationHistory");
    expect(allowed(["ADMIN"])).toBe(true);
    expect(allowed(["APP_GESTION_ACCESS", "GESTION_VENTAS"])).toBe(true);
    expect(allowed(["APP_GESTION_ACCESS"])).toBe(false);
    expect(allowed(["GESTION_VENTAS"])).toBe(false);
  });
});
