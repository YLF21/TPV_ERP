import { describe, expect, it } from "vitest";
import { assignColumn, originalAssignments } from "./columnMapping";
import type { SourceTable } from "./types";

const table: SourceTable = { name: "cliente", destination: "MASTER", category: "MASTER", status: "AVAILABLE", rowCount: 1,
  columns: [{ name: "NombreES", masked: false, mappingAllowed: true, defaultTargetFields: ["targetName"] },
    { name: "NombreCN", masked: false, mappingAllowed: true }, { name: "Password", masked: true, mappingAllowed: false }],
  mappingTargets: [{ field: "targetName", label: "targetName", valueType: "TEXT", defaultSourceFields: ["NombreES"], required: true }] };

describe("column assignments", () => {
  it("uses one global rule, replaces it without accumulation and restores original mapping", () => {
    const first = assignColumn([], table, "NombreCN", "targetName");
    expect(first[0]).toMatchObject({ type: "COLUMN_MAPPING", table: "cliente", sourceField: "NombreCN", targetField: "targetName" });
    expect(first[0].selection).toBeUndefined();
    expect(assignColumn(first, table, "NombreCN", "targetName")).toEqual(first);
    expect(originalAssignments(table.columns[0], table, first)).toEqual([]);
    expect(assignColumn(first, table, "NombreCN", "")).toEqual([]);
    expect(originalAssignments(table.columns[0], table, [])).toEqual(["targetName"]);
  });
  it("rejects protected, unknown and duplicate destination assignments", () => {
    expect(() => assignColumn([], table, "Password", "targetName")).toThrow("PLAN_COLUMN_PROTECTED");
    expect(() => assignColumn([], table, "NombreCN", "sql_arbitrary")).toThrow("PLAN_TARGET_FIELD_INVALID");
    const first = assignColumn([], table, "NombreCN", "targetName");
    expect(() => assignColumn(first, table, "NombreES", "targetName")).toThrow("PLAN_COLUMN_TARGET_DUPLICATE");
  });
});
