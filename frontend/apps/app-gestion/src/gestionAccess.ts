import { hasPermission, type Permission, type UserSession } from "@tpverp/app-common";

export type GestionModuleKey =
  | "gestion.sales"
  | "gestion.products"
  | "gestion.stock"
  | "gestion.customers"
  | "gestion.suppliers"
  | "gestion.users"
  | "gestion.roles"
  | "gestion.cashClosures"
  | "gestion.cashCurrentBalances"
  | "gestion.migrationHistory"
  | "gestion.verifactu"
  | "gestion.controlAlerts"
  | "gestion.documentTemplates";

const modulePermissions: Record<GestionModuleKey, Permission[]> = {
  "gestion.sales": ["GESTION_VENTAS"],
  "gestion.products": ["GESTION_PRODUCTO"],
  "gestion.stock": ["GESTION_PRODUCTO", "GESTION_ALMACEN", "WAREHOUSES_MANAGE"],
  "gestion.customers": ["GESTION_CLIENTE_PROVEEDOR"],
  "gestion.suppliers": ["GESTION_CLIENTE_PROVEEDOR", "GESTION_ALMACEN"],
  "gestion.users": ["GESTION_USUARIO"],
  "gestion.roles": ["ROLES_MANAGE"],
  "gestion.cashClosures": ["GESTION_CUENTAS", "CASH_READ"],
  "gestion.cashCurrentBalances": ["GESTION_CUENTAS", "CASH_READ"],
  "gestion.migrationHistory": [
    "GESTION_VENTAS",
    "GESTION_PRODUCTO",
    "GESTION_ALMACEN",
    "GESTION_CUENTAS",
    "CUSTOMER_RECEIVABLES_READ"
  ],
  "gestion.verifactu": ["VERIFACTU_READ"],
  "gestion.controlAlerts": ["CONTROL_ALERTS_READ", "CONTROL_ALERTS_MANAGE"],
  "gestion.documentTemplates": ["DOCUMENT_TEMPLATES_MANAGE"]
};

export function canOpenGestionModule(session: UserSession, module: GestionModuleKey): boolean {
  if (session.permissions.includes("ADMIN")) {
    return true;
  }
  return session.permissions.includes("APP_GESTION_ACCESS")
    && modulePermissions[module].some((permission) => session.permissions.includes(permission));
}

export function canManageTaxes(session: UserSession): boolean {
  return session.permissions.includes("ADMIN")
    || (session.permissions.includes("APP_GESTION_ACCESS")
      && session.permissions.includes("TAXES_MANAGE"));
}

export function canManageFamilies(session: UserSession): boolean {
  return hasPermission(session, "GESTION_PRODUCTO") || hasPermission(session, "PRODUCTS_WRITE");
}

export function visibleGestionModules(session: UserSession): GestionModuleKey[] {
  return (Object.keys(modulePermissions) as GestionModuleKey[])
    .filter((module) => canOpenGestionModule(session, module));
}
