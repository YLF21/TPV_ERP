import type { MigrationRule, SourceColumn, SourceTable } from "./types";

export function columnAssignment(rules: MigrationRule[], table: string, sourceField: string) {
  return rules.find((rule) => rule.type === "COLUMN_MAPPING" && rule.table === table && rule.sourceField === sourceField) as
    Extract<MigrationRule, { type: "COLUMN_MAPPING" }> | undefined;
}

export function originalAssignments(column: SourceColumn, table: SourceTable, rules: MigrationRule[]): string[] {
  return (column.defaultTargetFields ?? []).filter((field) => !rules.some((rule) => rule.table === table.name
    && ((rule.type === "COLUMN_MAPPING" && rule.targetField === field && rule.sourceField !== column.name)
      || (rule.type === "FIELD_MAPPING" && rule.targetField === field))));
}

export function assignColumn(rules: MigrationRule[], table: SourceTable, sourceField: string, targetField: string): MigrationRule[] {
  const column = table.columns.find((entry) => entry.name === sourceField);
  if (!column?.mappingAllowed || column.masked || table.status === "EXCLUDED") throw new Error("PLAN_COLUMN_PROTECTED");
  if (targetField && !table.mappingTargets?.some((target) => target.field === targetField)) throw new Error("PLAN_TARGET_FIELD_INVALID");
  if (targetField && rules.some((rule) => rule.table === table.name && rule.type === "COLUMN_MAPPING"
      && rule.targetField === targetField && rule.sourceField !== sourceField)) throw new Error("PLAN_COLUMN_TARGET_DUPLICATE");
  const old = columnAssignment(rules, table.name, sourceField);
  const next = rules.filter((rule) => rule !== old);
  if (!targetField) return next;
  if (next.length >= 1000) throw new Error("PLAN_RULES_INVALID");
  return [...next, { id: old?.id ?? crypto.randomUUID(), table: table.name, type: "COLUMN_MAPPING", sourceField, targetField }];
}
