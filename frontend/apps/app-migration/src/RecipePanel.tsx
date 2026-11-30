import { useState } from "react";
import { messages } from "./i18n";
import { w } from "./workspaceLabels";
import type { ColumnRecipe, Locale, MigrationPlan, MigrationSource } from "./types";

type Column = ColumnRecipe["columns"][number];
export function exportColumns(source: MigrationSource, plan: MigrationPlan): ColumnRecipe | null {
  if (!source.sourceSchemaVersion || plan.sourceSha256 !== source.sourceSha256) return null;
  const columns = plan.rules.flatMap(r => r.type === "COLUMN_MAPPING" && !r.selection
    ? [{ table: r.table, sourceField: r.sourceField, targetField: r.targetField }] : []);
  return columns.length ? {format: "MIGRACION_DATOS_COLUMNAS_V1", schemaVersion: source.sourceSchemaVersion, columns} : null;
}
export function columnDiff(source: MigrationSource, plan: MigrationPlan, column: Column): "incompatible"|"occupied"|"same"|"add" {
  const table = source.tables.find(t => t.name === column.table && t.status === "AVAILABLE");
  if (!table?.columns.some(c => c.name === column.sourceField && !c.masked && c.mappingAllowed)
      || !table.mappingTargets?.some(t => t.field === column.targetField)) return "incompatible";
  const rules = plan.rules.filter(r => r.table === column.table);
  if (rules.some(r => r.type === "FIELD_MAPPING" && r.targetField === column.targetField
      || r.type === "COLUMN_MAPPING" && ((r.sourceField === column.sourceField) !== (r.targetField === column.targetField)))) return "occupied";
  return rules.some(r => r.type === "COLUMN_MAPPING" && r.sourceField === column.sourceField && r.targetField === column.targetField) ? "same" : "add";
}
type Props = {source: MigrationSource; plan: MigrationPlan; locale: Locale; disabled: boolean;
  run(fn: () => Promise<void>): Promise<void>; onApply(plan: MigrationPlan): void};
export function RecipePanel({source, plan, locale, disabled, run, onApply}: Props) {
  const t = messages(locale);
  const [recipe, setRecipe] = useState<ColumnRecipe | null>(null);
  const [notice, setNotice] = useState<"savedRecipe" | "incompatibleVersion" | null>(null);
  const exported = exportColumns(source, plan);
  const diff = recipe?.columns.map(column => ({ column, state: columnDiff(source, plan, column) })) ?? [];
  const additions = diff.filter(r => r.state === "add");
  async function load() {
    const loaded = await window.migration?.loadTemplate?.();
    if (!loaded) return;
    const compatible = loaded.schemaVersion === source.sourceSchemaVersion;
    setNotice(compatible ? null : "incompatibleVersion"); setRecipe(compatible ? loaded : null);
  }
  return <details className="panel work-details"><summary>{w(locale,"template")}</summary>
    <p>{w(locale,"recipeHelp")}</p><div className="work-actions">
      <button type="button" disabled={disabled || !window.migration?.loadTemplate} onClick={() => void run(load)}>{w(locale,"loadRecipe")}</button>
      <button type="button" disabled={disabled || !exported || !window.migration?.saveTemplate} onClick={() => void run(async () => {
        if (exported && await window.migration!.saveTemplate!(exported)) setNotice("savedRecipe");
      })}>{w(locale,"saveRecipe")}</button></div>
    {notice && <p role="status">{w(locale,notice)}</p>}
    {recipe && <><h3>{w(locale,"diff")}</h3><div className="table-scroll"><table className="data-table"><thead>
      <tr><th>{t.table}</th><th>{t.source}</th><th>{t.columnAttribute}</th><th>{t.status}</th></tr></thead><tbody>
      {diff.map(({column:c,state}) => <tr key={c.table+":"+c.sourceField}><td>{c.table}</td><td>{c.sourceField}</td><td>{t[c.targetField as keyof typeof t] ?? c.targetField}</td><td>{w(locale,state)}</td></tr>)}
    </tbody></table></div><div className="work-actions"><button type="button" disabled={disabled} onClick={() => {setRecipe(null); setNotice(null);}}>{w(locale,"cancel")}</button>
      <button type="button" disabled={disabled || !additions.length || plan.rules.length + additions.length > 1000} onClick={() => {
        onApply({...plan, rules:[...plan.rules, ...additions.map(({column}) => ({ id:crypto.randomUUID(), type:"COLUMN_MAPPING" as const, ...column }))]});
        setRecipe(null); setNotice(null);
      }}>{w(locale,"apply")} ({additions.length})</button></div></>}
  </details>;
}
