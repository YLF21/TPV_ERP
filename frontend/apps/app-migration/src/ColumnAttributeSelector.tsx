import { columnAssignment, originalAssignments } from "./columnMapping";
import { messages } from "./i18n";
import type { Locale, MigrationRule, SourceColumn, SourceTable } from "./types";

type Props = { locale: Locale; column: SourceColumn; table: SourceTable; rules: MigrationRule[];
  disabled: boolean; onChange(sourceField: string, targetField: string): void };

export function ColumnAttributeSelector({ locale, column, table, rules, disabled, onChange }: Props) {
  const t = messages(locale);
  const label = (field: string) => field in t ? t[field as keyof typeof t] : field;
  const assignment = columnAssignment(rules, table.name, column.name);
  const defaults = originalAssignments(column, table, rules).map(label).join(" / ");
  if (column.masked) return <small className="column-protection">{t.masked}</small>;
  if (!column.mappingAllowed || !table.mappingTargets?.length) return <small className="column-protection">
    {defaults || (table.destination === "HISTORY" ? t.historicalOriginal : t.mappingProtected)}
  </small>;
  return <label className="column-attribute"><span>{t.columnAttribute}</span>
    <select aria-label={`${t.columnAttribute}: ${column.name}`} value={assignment?.targetField ?? ""} disabled={disabled}
      onChange={(event) => onChange(column.name, event.target.value)}>
      <option value="">{t.originalMapping}: {defaults || t.sourceOnly}</option>
      {table.mappingTargets.map((target) => {
        const owned = rules.some((rule) => rule.table === table.name && rule.type === "COLUMN_MAPPING"
          && rule.targetField === target.field && rule.sourceField !== column.name);
        const converted = rules.some((rule) => rule.table === table.name && rule.type === "FIELD_MAPPING" && rule.targetField === target.field);
        return <option key={target.field} value={target.field} disabled={owned || converted}>
          {label(target.label)}{target.required ? " *" : ""}{owned ? ` (${t.alreadyAssigned})` : converted ? ` (${t.rules})` : ""}
        </option>;
      })}
    </select>
  </label>;
}
