import type { MigrationPlan, MigrationRow, MigrationRule, RuleSelection, SavedMigrationPlan } from "./types";

export const emptyPlan = (sourceSha256: string): MigrationPlan => ({ version: 1, sourceSha256, rules: [] });

export function setCustomerDefaultCountry(plan: MigrationPlan, country: string): MigrationPlan {
  const conversions = { ...plan.conversions };
  if (country) conversions.customerDefaultCountry = country;
  else delete conversions.customerDefaultCountry;
  if (Object.keys(conversions).length) return { ...plan, conversions };
  const { conversions: _previous, ...rest } = plan;
  return rest;
}
export const sourceOnlyTableNames = ["country", "documentono", "hanzipinyin", "informeespecial", "inventariodocstock", "tablapropiedad"] as const;
export function setSourceOnlyTable(plan: MigrationPlan, table: string, authorized: boolean): MigrationPlan {
  if (!sourceOnlyTableNames.some((name) => name === table)) throw new Error("PLAN_SOURCE_ONLY_TABLE_INVALID");
  const selected = new Set(plan.sourceOnlyTables ?? []);
  if (authorized) selected.add(table); else selected.delete(table);
  const sourceOnlyTables = sourceOnlyTableNames.filter((name) => selected.has(name));
  const { sourceOnlyTables: _previous, ...rest } = plan;
  return sourceOnlyTables.length ? { ...rest, sourceOnlyTables } : rest;
}
export function matchesSource(document: SavedMigrationPlan, sourceSha256: string): boolean {
  return document.format === "MIGRACION_DATOS_PLAN_V1" && document.plan.version === 1
    && document.plan.sourceSha256 === sourceSha256
    && (document.resolution === null || document.resolution.sourceSha256 === sourceSha256);
}
export function positiveDecimal(value: string): boolean {
  return /^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(value) && /[1-9]/.test(value);
}
export function canonicalTaxPercent(value: string): string | null {
  const match = /^(0|[1-9]\d?|100)(?:\.(\d{1,2}))?$/.exec(value);
  if (!match || Number(match[1]) > 100 || (match[1] === "100" && /[1-9]/.test(match[2] ?? ""))) return null;
  return `${match[1]}.${(match[2] ?? "").padEnd(2, "0")}`;
}
export function selectionFor(scope: string, rowIds: string[], query: string, filters: Record<string, string>): RuleSelection | undefined {
  if (scope === "selected") {
    if (rowIds.length === 0) throw new Error("SELECTION_REQUIRED");
    return { rowIds: [...rowIds] };
  }
  if (scope === "filtered") return { query, filters: { ...filters } };
  return undefined;
}
export function validateRule(rule: MigrationRule): boolean {
  switch (rule.type) {
    case "ADDRESS_FIELD_OMISSION": {
      const [row] = rule.selection?.rowIds ?? [];
      return ["cliente","proveedor","clientesucursal","proveedorsucursal"].includes(rule.table)
        && rule.selection?.rowIds?.length === 1 && Object.keys(rule.selection).length === 1
        && typeof row === "string" && row.startsWith(rule.table + ":") && /^[1-9][0-9]*$/.test(row.slice(rule.table.length + 1))
        && typeof rule.expectedValue === "string" && !!rule.expectedValue.trim()
        && (rule.targetField === "targetCountry" ? ["CountryID","Pais"].includes(rule.sourceField)
          : rule.targetField === "targetPostalCode" && rule.sourceField === "CodigoPostal");
    }
    case "COLUMN_MAPPING": return Boolean(rule.sourceField && rule.targetField) && !rule.selection;
    case "PRODUCT_IDENTIFIER": return rule.table === "articulo";
    case "POINTS_TO_LOYALTY": return Boolean(rule.pointsField && rule.customerField)
      && positiveDecimal(rule.pointsPerUnit) && positiveDecimal(rule.eurosPerUnit) && rule.destination === "LOYALTY";
    case "FIELD_MAPPING": {
      if (!rule.targetField) return false;
      if (rule.constantValue === undefined) return Boolean(rule.sourceField) && rule.sourceField !== rule.targetField;
      if (!rule.constantValue.trim() || rule.sourceField) return false;
      if (rule.targetField === "targetPriceUseMode") return ["NORMAL", "OFFER_PRICE"].includes(rule.constantValue);
      if (rule.targetField === "targetOfferPrice") {
        const decimal = /^(0|[1-9]\d*)(?:\.(\d+))?$/.exec(rule.constantValue);
        if (!decimal) return false;
        const fraction = decimal[2] ?? "";
        // Validate exact thousandths as decimal text, without floating-point amounts.
        return !/[1-9]/.test(fraction.slice(3))
          && (decimal[1] !== "0" || /[1-9]/.test(fraction.slice(0, 2)));
      }
      if (["targetOfferStartsOn", "targetOfferEndsOn"].includes(rule.targetField)) {
        if (!/^\d{4}-\d{2}-\d{2}$/.test(rule.constantValue)) return false;
        const parsed = new Date(`${rule.constantValue}T00:00:00Z`);
        return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === rule.constantValue;
      }
      return true;
    }
    case "UNIT_FACTOR": return positiveDecimal(rule.factor) && rule.quantityFields.length > 0
      && !rule.priceFields.some((field) => rule.quantityFields.includes(field));
    case "DECIMAL_ROUNDING": return rule.fields.length > 0 && [2, 3].includes(rule.scale);
  }
}

export function displayValue(value: unknown, emptyLabel = "—"): string {
  if (value === null || value === undefined || value === "") return emptyLabel;
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

export const sourceFieldForTarget: Record<string, string> = {
  targetCode: "ArticuloID", targetBarcode: "CodigoBarra", targetRetailPrice: "PrecioDetalle", targetWholesalePrice: "PrecioMayor",
  targetMemberPrice: "PrecioSocio", targetCostPrice: "PrecioCoste", targetDocumentNumber: "CIF", targetCategoryId: "ClaseID", targetWarehouseId: "AlmacenID",
  targetOfferPrice: "PrecioOferta", targetPriceUseMode: "Oferta",
  targetName: "NombreES", targetTradeName: "NombreCN", targetDescription: "Descripcion", targetComments: "Observacion",
  targetAddress: "Domicilio", targetPostalCode: "CodigoPostal", targetCity: "Poblacion", targetProvince: "Provincia",
  targetCountry: "CountryID", targetPhone: "Telefono", targetEmail: "Email", targetContactName: "PersonaContacto", targetContactPhone: "Telefono2",
};
export function previewBefore(row: MigrationRow, field: string): unknown {
  if (row.issues.some(i => i.code === "ADDRESS_FIELD_OMITTED" && i.field === field)) {
    const change = row.changes.find(c => c.field === field && c.after === null);
    if (change) return change.before;
  }
  const original = sourceFieldForTarget[field] ?? field;
  if (Object.prototype.hasOwnProperty.call(row.source, original)) return row.source[original];
  return row.changes.find((change) => change.field === field)?.before;
}
