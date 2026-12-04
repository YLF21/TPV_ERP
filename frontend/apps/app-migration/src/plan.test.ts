import { describe, expect, it } from "vitest";
import { emptyPlan, matchesSource, positiveDecimal, previewBefore, selectionFor, setCustomerDefaultCountry, setSourceOnlyTable, validateRule } from "./plan";

describe("migration plan decisions", () => {
  it("keeps the customer country optional and preserves unrelated plan decisions", () => {
    const original = { ...emptyPlan("A".repeat(64)), sourceOnlyTables: ["country"] };
    const selected = setCustomerDefaultCountry(original, "ES");
    expect(selected).toMatchObject({ sourceOnlyTables: ["country"], conversions: { customerDefaultCountry: "ES" } });
    expect(setCustomerDefaultCountry(selected, "")).toEqual(original);
    expect(setCustomerDefaultCountry(emptyPlan("A".repeat(64)), "").conversions).toBeUndefined();
  });
  it("does not accept a plan or resolutions from another source", () => {
    const hash = "A".repeat(64);
    expect(matchesSource({ format: "MIGRACION_DATOS_PLAN_V1", plan: emptyPlan(hash), resolution: null }, hash)).toBe(true);
    expect(matchesSource({ format: "MIGRACION_DATOS_PLAN_V1", plan: emptyPlan(hash), resolution: null }, "B".repeat(64))).toBe(false);
  });
  it("does not authorize source-only tables by default and keeps other plan decisions on edits", () => {
    const original = { ...emptyPlan("A".repeat(64)), rules: [{ id: "rule", table: "articulo", type: "PRODUCT_IDENTIFIER" as const, mode: "KEEP" as const }] };
    expect(original.sourceOnlyTables).toBeUndefined();
    const selected = setSourceOnlyTable(original, "country", true);
    expect(selected).toMatchObject({ rules: original.rules, sourceOnlyTables: ["country"] });
    expect(setSourceOnlyTable(selected, "documentono", true).sourceOnlyTables).toEqual(["country", "documentono"]);
    expect(setSourceOnlyTable(selected, "country", false)).toEqual(original);
    expect(() => setSourceOnlyTable(original, "ticket", true)).toThrow("PLAN_SOURCE_ONLY_TABLE_INVALID");
  });
  it("requires explicit positive conversion rates and accepts decimal ratios", () => {
    for (const value of ["", "0", "0.00", "-1", "1e2", "1,5", "Infinity"]) expect(positiveDecimal(value)).toBe(false);
    for (const value of ["20", "1", "0.125"]) expect(positiveDecimal(value)).toBe(true);
    expect(validateRule({ id: "rule", table: "punto", type: "POINTS_TO_LOYALTY", pointsField: "Saldo", customerField: "EmpresaID", pointsPerUnit: "", eurosPerUnit: "", destination: "LOYALTY" })).toBe(false);
  });
  it("captures the chosen selection independently of later UI changes", () => {
    const selected = ["articulo:2"]; const filters = { ClaseID: "1" };
    const selection = selectionFor("selected", selected, "", filters);
    selected.push("articulo:3"); expect(selection?.rowIds).toEqual(["articulo:2"]);
    const filtered = selectionFor("filtered", [], "same", filters); filters.ClaseID = "2";
    expect(filtered?.filters).toEqual({ ClaseID: "1" });
    expect(() => selectionFor("selected", [], "", {})).toThrow("SELECTION_REQUIRED");
  });
  it("requires a choice for fiscal type constants and disjoint unit fields", () => {
    expect(validateRule({ id: "rule", table: "cliente", type: "FIELD_MAPPING", targetField: "targetDocumentType", constantValue: "" })).toBe(false);
    expect(validateRule({ id: "rule", table: "cliente", type: "FIELD_MAPPING", targetField: "targetDocumentType", constantValue: "NIF" })).toBe(true);
    expect(validateRule({ id: "rule", table: "stock", type: "UNIT_FACTOR", quantityFields: ["stock"], priceFields: ["stock"], factor: "12" })).toBe(false);
  });
  it("shows the original product identifier alongside a transformed destination field", () => {
    expect(previewBefore({ sourceRowId: "articulo:1", source: { ArticuloID: "0001", CodigoBarra: "0077" },
      result: { targetCode: "0077" }, changes: [], issues: [] }, "targetCode")).toBe("0001");
  });
  it("shows the original country code when comparing a mapped country", () => {
    expect(previewBefore({ sourceRowId: "cliente:1", source: { CountryID: "ES" },
      result: { targetCountry: "CN" }, changes: [], issues: [] }, "targetCountry")).toBe("ES");
  });
  it("rejects an invalid offer date or a made-up activation mode", () => {
    const base = { id: "rule", type: "FIELD_MAPPING" as const, table: "articulo" };
    expect(validateRule({ ...base, targetField: "targetOfferStartsOn", constantValue: "2026-02-30" })).toBe(false);
    expect(validateRule({ ...base, targetField: "targetOfferStartsOn", constantValue: "2026-02-28" })).toBe(true);
    expect(validateRule({ ...base, targetField: "targetPriceUseMode", constantValue: "AUTO" })).toBe(false);
    expect(validateRule({ ...base, targetField: "targetPriceUseMode", constantValue: "NORMAL" })).toBe(true);
  });
  it("requires an active offer price of at least one cent with exact thousandths", () => {
    const base = { id: "rule", type: "FIELD_MAPPING" as const, table: "articulo", targetField: "targetOfferPrice" };
    for (const constantValue of ["", "0", "0.009", "0.001", "-1", "1.0001", "1e2", "0,01"]) {
      expect(validateRule({ ...base, constantValue })).toBe(false);
    }
    for (const constantValue of ["0.01", "0.011", "1", "10.999", "0.0100"]) {
      expect(validateRule({ ...base, constantValue })).toBe(true);
    }
  });
});
