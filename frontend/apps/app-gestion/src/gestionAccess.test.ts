import { describe, expect, it } from "vitest";
import type { UserSession } from "@tpverp/app-common";
import { canManageFamilies, canManageTaxes, canOpenGestionModule, visibleGestionModules } from "./gestionAccess";

function session(permissions: UserSession["permissions"]): UserSession {
  return { username: "user", displayName: "USER", permissions };
}

it("allows tax management independently of ADMIN", () => {
  expect(canManageTaxes(session(["TAXES_MANAGE"]))).toBe(false);
  expect(canManageTaxes(session(["APP_GESTION_ACCESS", "TAXES_MANAGE"]))).toBe(true);
});

it("allows family maintenance only to product managers", () => {
  expect(canManageFamilies(session(["ADMIN"]))).toBe(true);
  expect(canManageFamilies(session(["GESTION_PRODUCTO"]))).toBe(true);
  expect(canManageFamilies(session(["PRODUCTS_WRITE"]))).toBe(true);
  expect(canManageFamilies(session(["APP_GESTION_ACCESS"]))).toBe(false);
});

describe("APP GESTION module access", () => {
  it("does not turn app access into module access", () => {
    expect(visibleGestionModules(session(["APP_GESTION_ACCESS"]))).toEqual([]);
  });

  it("opens stock to product or warehouse managers", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_PRODUCTO"]),
      "gestion.stock"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_ALMACEN"]),
      "gestion.stock"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "WAREHOUSES_MANAGE"]),
      "gestion.stock"
    )).toBe(true);
  });

  it("does not use a module permission as app access", () => {
    expect(canOpenGestionModule(session(["GESTION_PRODUCTO"]), "gestion.products")).toBe(false);
  });

  it("keeps role administration separate from user management", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "ROLES_MANAGE"]),
      "gestion.roles"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "ROLES_MANAGE"]),
      "gestion.users"
    )).toBe(false);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_USUARIO"]),
      "gestion.users"
    )).toBe(true);
  });

  it("allows ADMIN into every module", () => {
    expect(visibleGestionModules(session(["ADMIN"]))).toHaveLength(13);
  });

  it("opens data migration history to the existing sales and purchase readers", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_VENTAS"]),
      "gestion.migrationHistory"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"]),
      "gestion.migrationHistory"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_PRODUCTO"]),
      "gestion.migrationHistory"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_ALMACEN"]),
      "gestion.migrationHistory"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "CUSTOMER_RECEIVABLES_READ"]),
      "gestion.migrationHistory"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["GESTION_VENTAS"]),
      "gestion.migrationHistory"
    )).toBe(false);
  });

  it("opens document templates only with APP GESTION access and template management", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "DOCUMENT_TEMPLATES_MANAGE"]),
      "gestion.documentTemplates"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["DOCUMENT_TEMPLATES_MANAGE"]),
      "gestion.documentTemplates"
    )).toBe(false);
  });

  it("opens cash closures only to accounting or cash readers through APP GESTION", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"]),
      "gestion.cashClosures"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "CASH_READ"]),
      "gestion.cashClosures"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_VENTAS"]),
      "gestion.cashClosures"
    )).toBe(false);
    expect(canOpenGestionModule(
      session(["CASH_READ"]),
      "gestion.cashClosures"
    )).toBe(false);
  });

  it("opens current cash balances only to accounting or cash readers through APP GESTION", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_CUENTAS"]),
      "gestion.cashCurrentBalances"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "CASH_READ"]),
      "gestion.cashCurrentBalances"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "GESTION_VENTAS"]),
      "gestion.cashCurrentBalances"
    )).toBe(false);
    expect(canOpenGestionModule(
      session(["CASH_READ"]),
      "gestion.cashCurrentBalances"
    )).toBe(false);
  });

  it("opens VeriFactu only with APP GESTION access and fiscal read permission", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "VERIFACTU_READ"]),
      "gestion.verifactu"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["VERIFACTU_READ"]),
      "gestion.verifactu"
    )).toBe(false);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "VERIFACTU_MANAGE"]),
      "gestion.verifactu"
    )).toBe(false);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "VERIFACTU_CORRECT"]),
      "gestion.verifactu"
    )).toBe(false);
  });

  it("opens control alerts to readers and managers only through APP GESTION", () => {
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "CONTROL_ALERTS_READ"]),
      "gestion.controlAlerts"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["APP_GESTION_ACCESS", "CONTROL_ALERTS_MANAGE"]),
      "gestion.controlAlerts"
    )).toBe(true);
    expect(canOpenGestionModule(
      session(["CONTROL_ALERTS_MANAGE"]),
      "gestion.controlAlerts"
    )).toBe(false);
  });
});
