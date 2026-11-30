import { useState } from "react";
import type { Locale, MigrationPlan, MigrationSource, SourceTable } from "./types";
import { messages, migrationExclusionMessage } from "./i18n";
import { sourceOnlyTableNames } from "./plan";
import { businessGroup, dispositionLabel, w } from "./workspaceLabels";

export function ScopePanel({source, plan, locale, disabled, onSourceOnlyChange, openTable}: {source:MigrationSource; plan:MigrationPlan;
  locale:Locale; disabled:boolean; onSourceOnlyChange(table:string, authorized:boolean):void; openTable(t:SourceTable):void}) {
  const [expanded, setExpanded] = useState<string | null>(null);
  const [visible, setVisible] = useState(false);
  const [saveState,setSaveState]=useState<"matrixSaved"|"matrixFailed"|null>(null);
  const [saving,setSaving]=useState(false);
  const t = messages(locale);
  const sourceOnlyTables = sourceOnlyTableNames.map(name => source.tables.find(table => table.name === name)).filter((table):table is SourceTable => Boolean(table));
  const partyOmissions = plan.sourceOnlyParties;
  return <details className="panel work-details" onToggle={e => setVisible(e.currentTarget.open)}><summary>{w(locale,"coverage")} · {source.tableCount.toLocaleString(locale)} {t.tables}</summary>
    {visible && <><p>{w(locale,"coverageHelp")}</p>{partyOmissions && <div className="source-only-authorization" role="note">
      <strong>{w(locale,"sourceOnlyPartiesTitle")}</strong><p>{w(locale,"sourceOnlyPartiesHelp")}</p>
      <dl className="reconciliation-summary"><div><dt>{w(locale,"customers")}</dt><dd>{(partyOmissions.cliente?.length ?? 0).toLocaleString(locale)}</dd></div>
        <div><dt>{w(locale,"suppliers")}</dt><dd>{(partyOmissions.proveedor?.length ?? 0).toLocaleString(locale)}</dd></div></dl>
      </div>}{sourceOnlyTables.length > 0 && <fieldset className="source-only-authorization" disabled={disabled}>
      <legend>{w(locale,"sourceOnlyAuthorization")}</legend><p>{w(locale,"sourceOnlyHelp")}</p>
      <div className="source-only-options">{sourceOnlyTables.map(table => <label key={table.name}>
        <input type="checkbox" checked={Boolean(plan.sourceOnlyTables?.includes(table.name))} disabled={table.rowCountKnown===false}
          onChange={event => onSourceOnlyChange(table.name,event.currentTarget.checked)} />
        <span>{w(locale,"authorizeSourceOnly")} <code>{table.name}</code> · {table.rowCountKnown===false ? w(locale,"countUnavailable") : `${table.rowCount.toLocaleString(locale)} ${t.rows}`}</span>
      </label>)}</div></fieldset>}<div className="work-actions"><button type="button" disabled={saving || !window.migration?.saveCoverage} onClick={()=>{setSaving(true);setSaveState(null);
      void window.migration!.saveCoverage!().then(saved=>{if(saved)setSaveState("matrixSaved");}).catch(()=>setSaveState("matrixFailed")).finally(()=>setSaving(false));
    }}>{w(locale,"exportMatrix")}</button>{saveState && <span role="status">{w(locale,saveState)}</span>}</div><div className="table-scroll matrix-scroll"><table className="data-table"><thead><tr>
      <th>{w(locale,"business")}</th><th>{t.table}</th><th>{t.rows}</th><th>{w(locale,"disposition")}</th><th>{w(locale,"fields")}</th><th>{t.detail}</th>
    </tr></thead><tbody>{source.tables.map(s => <ScopeRow key={s.name} s={s} expanded={expanded===s.name} toggle={()=>setExpanded(expanded===s.name ? null : s.name)} openTable={openTable} locale={locale}/>)}</tbody></table></div></>}
  </details>;
}
function ScopeRow({s,expanded,toggle,openTable,locale}:{s:SourceTable;expanded:boolean;toggle():void;openTable(t:SourceTable):void;locale:Locale}) {
  const t=messages(locale);
  return <><tr><td>{w(locale,businessGroup(s))}</td><th scope="row">{s.name}</th><td>{s.rowCountKnown===false ? "—" : s.rowCount.toLocaleString(locale)}</td>
    <td>{dispositionLabel(locale,s.scopeStatus ?? (s.status==="EXCLUDED" ? "EXCLUDED" : ""))}
      {s.exclusionReason && <small>{migrationExclusionMessage(locale,s.exclusionReason)}</small>}{s.scopeReason && !s.exclusionReason && <small>{dispositionLabel(locale,s.scopeReason)}</small>}</td>
    <td><button type="button" aria-expanded={expanded} onClick={toggle}>{w(locale,"fields")} ({s.columns.length})</button></td>
    <td><button type="button" onClick={()=>openTable(s)}>{w(locale,"overview")}</button></td></tr>
    {expanded && <tr><td colSpan={6}><table className="data-table"><thead><tr><th>{t.field}</th><th>{w(locale,"disposition")}</th><th>{t.columnAttribute}</th></tr></thead>
      <tbody>{s.columns.map(c=><tr key={c.name}><th scope="row">{c.name}</th><td>{c.masked ? t.masked : dispositionLabel(locale,c.disposition)}</td>
        <td>{(c.targetFields ?? c.defaultTargetFields ?? []).map(k=>t[k as keyof typeof t] ?? k).join(", ") || "—"}</td></tr>)}</tbody></table></td></tr>}</>;
}
