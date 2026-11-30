import { messages } from "./i18n";
import type { AddressOmissionCandidate, Locale, MigrationPlan, MigrationRow } from "./types";

type Props = { locale: Locale; plan: MigrationPlan; row: MigrationRow; table: string; disabled: boolean;
  onChange(plan: MigrationPlan): void };

// The engine supplies the eligible fields, including applied omissions: the UI never infers a country or a length limit.
export function AddressFieldOmissions({ locale, plan, row, table, disabled, onChange }: Props) {
  const t = messages(locale);
  const candidates = row.addressFieldOmissionCandidates ?? [];
  if (!candidates.length) return null;
  const existing = (c: AddressOmissionCandidate) => plan.rules.find(r => r.type === "ADDRESS_FIELD_OMISSION"
    && r.table === table && r.selection.rowIds[0] === row.sourceRowId && r.targetField === c.targetField);
  return <fieldset className="rule-form" disabled={disabled}><legend>{t.ADDRESS_FIELD_OMISSION}</legend>
    <p>{t.addressOmissionHint}</p>
    {candidates.map(c => {
      const rule = existing(c);
      const label = rule ? t.undoOmission : t.leaveEmpty;
      return <div className="work-actions" key={c.targetField}><span><strong>{t[c.targetField]}</strong> · {c.expectedValue}</span>
        <button type="button" aria-label={label + " · " + t[c.targetField]} disabled={!rule && plan.rules.length >= 1000} onClick={() => {
          if (disabled || !row.sourceRowId.startsWith(table + ":")) return;
          onChange({ ...plan, rules: rule ? plan.rules.filter(r => r.id !== rule.id) : [...plan.rules, {
            id: crypto.randomUUID(), type: "ADDRESS_FIELD_OMISSION", table, targetField: c.targetField, sourceField: c.sourceField,
            expectedValue: c.expectedValue, selection: { rowIds: [row.sourceRowId] },
          }] });
        }}>{label}</button></div>;
    })}
  </fieldset>;
}
