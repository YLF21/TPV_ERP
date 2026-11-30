import { messages, migrationIssueHelp } from "./i18n";
import { displayValue } from "./plan";
import type { IssueLocation, Locale, MigrationPlan, MigrationSource, Simulation } from "./types";
import { w } from "./workspaceLabels";

export function issueRoute(code:string): "rules" | "conflicts" | "unsupported" | "origin" {
  if (/^(TECHNICIAN_RESOLUTIONS_REQUIRED|RESOLUTION_VALUE_REQUIRED|FISCAL_DOCUMENT_(NUMBER|TYPE)_REQUIRED)$/.test(code)) return "conflicts";
  if (code === "SHARED_PRODUCT_BARCODE_OMITTED") return "origin";
  if (/^(SOURCE_SCHEMA_|SOURCE_TABLE_UNREVIEWED_|UNMAPPED_TABLE_|SOURCE_TYPED_VALIDATION_FAILED|STOCK_PROPERTY_VARIANT_UNSUPPORTED|PRODUCT_MULTIPLE_BARCODE_PRESENT|TAX_PERCENTAGE_CENT_ROUNDING_REQUIRED)/.test(code)) return "unsupported";
  if (/^(MAPPING_|COLUMN_MAPPING_|PRODUCT_OFFER_|PRODUCT_TAX_INCLUDED_|PRODUCT_UNIT_|POINTS_CONVERSION_REQUIRED|BARCODE_REQUIRED_FOR_|DECIMAL_PRECISION_REQUIRES_DECISION|STOCK_EFFECTIVE_KEY_COLLISION)/.test(code)) return "rules";
  return "origin";
}
type Props={locale:Locale; simulation:Simulation; plan:MigrationPlan; source:MigrationSource;
  locate(location:IssueLocation):void; resolve(route:"rules"|"conflicts",table?:string):void};
export function SimulationWork({locale,simulation,plan,source,locate,resolve}:Props){
  const t=messages(locale);
  return <>{Boolean(simulation.issues.length) && <div className="table-scroll"><table className="data-table"><thead><tr><th>{t.issue}</th><th>{t.count}</th><th>{w(locale,"work")}</th><th>{w(locale,"locations")}</th></tr></thead>
    <tbody>{simulation.issues.map(issue=>{
      const route=issueRoute(issue.code);
      const sourceOnly = issue.code.startsWith("SOLO_ORIGEN_");
      const inferred = issue.code.replace(/^(UNMAPPED_TABLE_|SOURCE_TABLE_UNREVIEWED_|SOLO_ORIGEN_)/,"").toLowerCase();
      const first=issue.locations?.[0]?.table ?? (source.tables.some(s=>s.name===inferred) ? inferred :
        /^(PRODUCT_|BARCODE_|SHARED_PRODUCT_BARCODE_)/.test(issue.code) ? "articulo" : issue.code.startsWith("POINTS_") ? "punto" : undefined);
      const canResolve = route==="conflicts" || (route==="rules" && !!first);
      const help=sourceOnly ? w(locale,"sourceOnlyWarning") : migrationIssueHelp(locale,issue.code) ?? (issue.code.startsWith("DEBT_") ? w(locale,"debtAction") :
        route==="unsupported" ? w(locale,"unsupportedAction") : route==="origin" ? w(locale,"sourceAction") : undefined);
      return <tr key={issue.code}><th scope="row">{issue.code}{help && <small>{help}</small>}</th><td>{issue.count.toLocaleString(locale)}{issue.countUnit === "GROUPS" && <> {t.groups}</>}</td>
        <td>{canResolve ? <button type="button" onClick={()=>resolve(route as "rules"|"conflicts",first)}>{w(locale,"resolver")}</button> :
          w(locale,sourceOnly ? "SOURCE_ONLY" : route==="unsupported" ? "unsupported" : issue.severity==="WARNING" ? "investigate" : "origin")}</td>
        <td>{issue.locations?.length ? <details><summary>{w(locale,issue.locations.some(x=>x.sourceRowId)?"locations":"tableEvidence")} ({issue.locations.length})</summary>
          {issue.locations.map((x,i)=><button className="source-link" type="button" key={i} onClick={()=>locate(x)}>{x.sourceRowId || x.table}{x.field ? " · "+x.field : ""}</button>)}
          {issue.locationsTruncated && <small>{w(locale,"moreLocations")}</small>}</details>
          : first ? <button className="source-link" type="button" onClick={()=>locate({table:first})}>{first}</button> : "—"}</td></tr>;
    })}</tbody></table></div>}
    {!!simulation.ruleImpacts?.length && <details className="work-details"><summary>{w(locale,"effect")}</summary><div className="table-scroll">
      <table className="data-table"><thead><tr><th>{t.rules}</th><th>{t.scope}</th><th>{w(locale,"matched")}</th><th>{w(locale,"changed")}</th><th>{w(locale,"example")}</th></tr></thead>
      <tbody>{simulation.ruleImpacts.map(i=>{const r=plan.rules.find(r=>r.id===i.ruleId);return r && <tr key={r.id}><th scope="row">{r.table} · {t[r.type]}
        {r.type==="COLUMN_MAPPING" && <small>{r.sourceField} → {t[r.targetField as keyof typeof t] ?? r.targetField}</small>}</th>
        <td>{r.selection?.rowIds ? t.selectedRows : r.selection ? t.filteredRows : t.allRows}</td><td>{i.matchedRows.toLocaleString(locale)}</td><td>{i.changedRows.toLocaleString(locale)}</td>
        <td>{i.example ? <>{t[i.example.field as keyof typeof t] ?? i.example.field}: {displayValue(i.example.before)} → {displayValue(i.example.after)}</> : "—"}</td></tr>})}</tbody></table></div></details>}
  </>;
}
