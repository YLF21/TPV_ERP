import { useCallback, useEffect, useRef, useState } from "react";
import { ConflictEditor, partyComplete } from "./ConflictEditor";
import { PartyReviewWork } from "./PartyReviewWork";
import type { Section as ConflictSection } from "./ConflictEditor";
import { AddressFieldOmissions } from "./AddressFieldOmissions";
import { RuleEditor } from "./RuleEditor";
import { OpenPriceBootstrap } from "./OpenPriceBootstrap";
import { CustomerDefaultCountry } from "./CustomerDefaultCountry";
import { RecipePanel } from "./RecipePanel";
import { ScopePanel } from "./ScopePanel";
import { SimulationWork } from "./SimulationWork";
import { DebtEvidencePanel } from "./DebtEvidencePanel";
import { PendingReceipt } from "./PendingReceipt";
import { businessGroup, w } from "./workspaceLabels";
import { TargetPanel } from "./TargetPanel";
import { ColumnAttributeSelector } from "./ColumnAttributeSelector";
import { assignColumn } from "./columnMapping";
import { hasLegacyVoucherChoices, rebaseResolution } from "./rebaseResolution";
import { extractOperationErrorCode, messages, migrationExclusionMessage, operationErrorMessage } from "./i18n";
import { displayValue, emptyPlan, matchesSource, previewBefore, setCustomerDefaultCountry, setSourceOnlyTable, sourceFieldForTarget } from "./plan";
import type { IssueLocation, Locale, MigrationPlan, MigrationResolution, MigrationSource, RowsPage, Simulation, SourceTable } from "./types";

type Section = "data" | "rules" | "conflicts" | "simulation" | "destination";
export function MigrationApp() {
  const [locale, setLocale] = useState<Locale>("es");
  const t = messages(locale);
  const bridge = window.migration;
  const [source, setSource] = useState<MigrationSource | null>(null);
  const [plan, setPlan] = useState<MigrationPlan | null>(null);
  const [resolution, setResolution] = useState<MigrationResolution | null>(null);
  const [section, setSection] = useState<Section>("data");
  const [reviewVisited, setReviewVisited] = useState(false);
  const [reviewEpoch, setReviewEpoch] = useState(0);
  const [conflictSection, setConflictSection] = useState<ConflictSection>("clients");
  const [returnToIssues, setReturnToIssues] = useState<"conflicts"|"simulation"|null>(null);
  const returnFocus = useRef<HTMLElement | null>(null);
  const [rowLookup, setRowLookup] = useState<string>();
  const [targetStage, setTargetStage] = useState<"review"|"checked"|"unknown"|"confirmed">("review");
  const tableFocus = useRef(false);
  const sourceLookup = useRef<{ table: string; sourceId: string; field: string } | null>(null);
  const [activeTable, setActiveTable] = useState("");
  const [category, setCategory] = useState("");
  const [search, setSearch] = useState("");
  const [query, setQuery] = useState("");
  const [filterField, setFilterField] = useState("");
  const [filterValue, setFilterValue] = useState("");
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(50);
  const [sortBy, setSortBy] = useState<string>();
  const [direction, setDirection] = useState<"ASC" | "DESC">("ASC");
  const [rowsPage, setRowsPage] = useState<RowsPage | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [activeRowId, setActiveRowId] = useState<string | null>(null);
  const [simulation, setSimulation] = useState<Simulation | null>(null);
  const [simulationPreview, setSimulationPreview] = useState(false);
  const [legacyProductOwnerDiscarded, setLegacyProductOwnerDiscarded] = useState(false);
  const [dirty, setDirty] = useState(false);
  const [reviewDrafts, setReviewDrafts] = useState(false);
  const [busy, setBusy] = useState(false);
  const [rowsBusy, setRowsBusy] = useState(false);
  const [error, setError] = useState("");
  const [saved, setSaved] = useState(false);
  const [prepared, setPrepared] = useState(false);
  const editsLocked = prepared || targetStage==="confirmed" || targetStage==="unknown";
  const rowRequest = useRef(0);
  const tableElement = useRef<HTMLTableElement>(null);
  const table = source?.tables.find((entry) => entry.name === activeTable);
  const activeRow = rowsPage?.rows.find((row) => row.sourceRowId === activeRowId);
  useEffect(() => { document.documentElement.lang = locale; document.title = t.title; bridge?.setLocale(locale); }, [locale, t.title, bridge]);
  useEffect(() => { bridge?.setDirty(dirty || reviewDrafts); }, [bridge, dirty, reviewDrafts]);
  const showError = useCallback((cause: unknown) => {
    const message = cause instanceof Error ? cause.message : "";
    setError(extractOperationErrorCode(message));
  }, []);
  const run = useCallback(async (action: () => Promise<void>) => {
    setBusy(true); setError(""); setSaved(false);
    try { await action(); } catch (cause) { showError(cause); } finally { setBusy(false); }
  }, [showError]);
  function changed() { setDirty(true); setSaved(false); setSimulation(null); setSimulationPreview(false); }
  function mapColumn(sourceField: string, targetField: string) {
    if (!plan || !table || busy || editsLocked) return;
    try { setPlan({ ...plan, rules: assignColumn(plan.rules, table, sourceField, targetField) }); setError(""); changed(); }
    catch (cause) { showError(cause); }
  }
  function chooseTable(next: SourceTable) {
    sourceLookup.current = null;
    setRowLookup(undefined);
    setActiveTable(next.name); setPage(0); setSearch(""); setQuery(""); setFilters({}); setFilterField(""); setFilterValue("");
    setSelected([]); setActiveRowId(null); setSortBy(undefined); setDirection("ASC"); setRowsPage(null);
  }
  function locateSource(tableName: "cliente" | "proveedor" | "articulo" | "vale", sourceId: string) {
    const next = source?.tables.find((entry) => entry.name === tableName && entry.status === "AVAILABLE");
    const field = tableName === "articulo" ? "ArticuloID" : tableName === "vale" ? "DocumentoNo" : "EmpresaID";
    if (!next || !next.columns.some((column) => column.name === field && !column.masked)) return;
    chooseTable(next);
    sourceLookup.current = { table: tableName, sourceId, field };
    setCategory("");
    setFilters({ [field]: sourceId });
    setFilterField(field);
    setFilterValue(sourceId);
    returnFocus.current=document.activeElement as HTMLElement;
    setReturnToIssues("conflicts");
    setSection("data");
  }
  function locateIssue(x:IssueLocation) {
    const next=source?.tables.find(e=>e.name===x.table); if(!next) return;
    returnFocus.current=document.activeElement as HTMLElement;
    chooseTable(next); setCategory(""); setReturnToIssues("simulation"); setSection("data");
    if(x.sourceRowId) setRowLookup(x.sourceRowId);
    else if(x.filters) setFilters(x.filters);
  }
  function goBack() {
    if (!returnToIssues) return;
    setSection(returnToIssues); setReturnToIssues(null);
    requestAnimationFrame(()=>returnFocus.current?.focus());
  }
  async function open() {
    if (!bridge) return;
    await run(async () => {
      const opened = await bridge.openSource();
      if (!opened) return;
      rowRequest.current++;
      setSource(opened); setPlan(emptyPlan(opened.sourceSha256)); setResolution(null); setSimulation(null); setSimulationPreview(false); setLegacyProductOwnerDiscarded(false);
      setDirty(false); setReviewDrafts(false); setPrepared(false); setSection("data"); setCategory("");
      setReviewVisited(false); setReviewEpoch(value => value + 1);
      setConflictSection("clients"); setReturnToIssues(null); setTargetStage("review"); sourceLookup.current = null;
      const first = opened.tables.find((entry) => entry.name === "articulo" && entry.status === "AVAILABLE")
        ?? opened.tables.find((entry) => entry.status === "AVAILABLE") ?? opened.tables[0];
      if (first) chooseTable(first);
      const template = await bridge.command<MigrationResolution>("RESOLUTIONS", { plan: emptyPlan(opened.sourceSha256) });
      setResolution({ ...template, productIdentifiers: template.productIdentifiers.map(item => ({ ...item, selectedOwnerSourceId: null })) });
    });
  }
  async function loadPlan() {
    if (!bridge || !source) return;
    await run(async () => {
      const loaded = await bridge.loadPlan();
      if (!loaded) return;
      if (!matchesSource(loaded, source.sourceSha256)) throw new Error("MIGRATION_SOURCE_MISMATCH");
      const template = await bridge.command<MigrationResolution>("RESOLUTIONS", { plan: loaded.plan });
      if (loaded.resolution && !template) throw new Error("RESOLUTION_TEMPLATE_MISSING");
      if (hasLegacyVoucherChoices(loaded.resolution) && !window.confirm(t.legacyVoucherChoicesConfirm)) return;
      setLegacyProductOwnerDiscarded(Boolean(loaded.resolution?.productIdentifiers.some(item => item.selectedOwnerSourceId)));
      setPlan(loaded.plan); setResolution(loaded.resolution && template ? rebaseResolution(template, loaded.resolution)
        : { ...template, productIdentifiers: template.productIdentifiers.map(item => ({ ...item, selectedOwnerSourceId: null })) });
      setReviewDrafts(false);
      setReviewEpoch(value => value + 1);
      setDirty(false); setSimulation(null); setSimulationPreview(false);
    });
  }
  async function savePlan(): Promise<boolean> {
    if (!bridge || !plan) return false;
    setBusy(true); setError(""); setSaved(false);
    try {
      const written = await bridge.savePlan({ format: "MIGRACION_DATOS_PLAN_V1", plan, resolution });
      if (written) { setDirty(false); setSaved(true); }
      return written;
    } catch (cause) { showError(cause); return false; }
    finally { setBusy(false); }
  }
  async function applyPartyReview(value: MigrationPlan): Promise<void> {
    if (!bridge) return;
    // A reviewed party changes the engine's conflict inventory. Never keep obsolete party tokens.
    const fresh = resolution ? await bridge.command<MigrationResolution>("RESOLUTIONS", { plan: value }) : null;
    if (resolution && !fresh) throw new Error("RESOLUTION_TEMPLATE_MISSING");
    setResolution(resolution && fresh ? rebaseResolution(fresh, resolution) : null);
    setPlan(value); changed();
  }
  async function simulate() {
    if (!bridge || !plan) return;
    const incomplete = !resolution || resolution.parties.some(item => !partyComplete(item));
    await run(async () => {
      const result = await bridge.command<Simulation>("SIMULATE", { plan, ...(!incomplete && resolution ? { resolution } : {}) });
      setSimulation(result); setSimulationPreview(incomplete);
    });
  }
  useEffect(() => {
    if (!bridge || !source || !table || !plan || table.status === "EXCLUDED") { setRowsBusy(false); return; }
    const request = ++rowRequest.current;
    setRowsBusy(true);
    bridge.command<RowsPage>("ROWS", { table: table.name, page, size, query, filters, ...(rowLookup ? {sourceRowId:rowLookup} : {}), ...(sortBy ? { sortBy } : {}), direction, plan })
      .then((result) => { if (request === rowRequest.current) {
        setRowsPage(result);
        const lookup = sourceLookup.current;
        if (lookup?.table === result.table) {
          const row = result.rows.find((entry) => String(entry.source[lookup.field] ?? "") === lookup.sourceId);
          setActiveRowId(row?.sourceRowId ?? null);
          sourceLookup.current = null;
        } else if (rowLookup) setActiveRowId(result.rows.find(r=>r.sourceRowId===rowLookup)?.sourceRowId ?? null);
        else setActiveRowId(current => result.rows.some(r=>r.sourceRowId===current) ? current : null);
        if (tableFocus.current) { tableFocus.current=false; requestAnimationFrame(()=>tableElement.current?.querySelector<HTMLElement>("tbody tr[tabindex='0']")?.focus()); }
      } })
      .catch((cause) => { if (request === rowRequest.current) { setRowsPage(null); showError(cause); } })
      .finally(() => { if (request === rowRequest.current) setRowsBusy(false); });
    return () => { if (request === rowRequest.current) rowRequest.current++; };
  }, [bridge, source, table, plan, page, size, query, filters, sortBy, direction, rowLookup, showError]);
  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      if ((event.ctrlKey || event.metaKey) && ["o", "s"].includes(event.key.toLowerCase())) {
        event.preventDefault();
        if (busy || prepared) return;
        if (event.key.toLowerCase() === "o") void open(); else void savePlan();
      }
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  });
  function toggleRow(id: string) { setSelected((before) => before.includes(id) ? before.filter((value) => value !== id) : [...before, id]); }
  const rowIds = rowsPage?.rows.map((row) => row.sourceRowId) ?? [];
  const allSelected = rowIds.length > 0 && rowIds.every((id) => selected.includes(id));
  const categories = [...new Set(source?.tables.map(businessGroup) ?? [])];
  const visibleTables = source?.tables.filter((entry) => !category || businessGroup(entry) === category) ?? [];
  const originalColumns = table?.columns ?? rowsPage?.columns ?? [];
  const resultFields = [...new Set(rowsPage?.rows.flatMap((row) => Object.keys(row.result).filter((field) => field.startsWith("target"))) ?? [])];
  const columns = [...new Set([...originalColumns.map((column) => column.name), ...resultFields])]
    .map((name) => ({ name, sourceColumn: originalColumns.find((column) => column.name === name),
      sortField: originalColumns.some((column) => !column.masked && column.name === (sourceFieldForTarget[name] ?? name)) ? sourceFieldForTarget[name] ?? name : undefined }));
  const fieldLabel = (field: string) => field in t ? t[field as keyof typeof t] : field;
  return <div className="migration-app">
    <a href="#migration-content" className="skip-link">{t.skip}</a>
    <header className="app-header"><div><h1>{t.title}</h1><p>{t.technician}</p></div>
      <div className="header-actions"><button type="button" className="primary" disabled={busy || prepared || !bridge} onClick={() => void open()}>{t.open}</button>
        <button type="button" disabled={busy || editsLocked || !source} onClick={() => void loadPlan()}>{t.load}</button>
        <button type="button" disabled={busy || !plan} onClick={() => void savePlan()}>{t.save}</button>
        <label className="language-select"><span className="sr-only">{t.language}</span><select value={locale} onChange={(event) => setLocale(event.target.value as Locale)}>
          <option value="es">Español</option><option value="en">English</option><option value="zh">中文</option></select></label>
      </div></header>
    <div role="status" className="status-bar" aria-live="polite"><span>{w(locale,targetStage==="confirmed" || targetStage==="unknown" ? targetStage : !source ? "empty" : prepared ? "prepared" : targetStage==="checked" ? "checked" : simulation ? simulation.accepted && !simulationPreview ? "approved" : "blocked" : "review")}{busy || rowsBusy ? " · "+t.loading : reviewDrafts || dirty ? " · "+t.unsaved : saved ? " · "+t.saved : ""}</span>
      {source && <span>{source.totalRows.toLocaleString(locale)} {w(locale,"indexed")}{source.countedExcludedRows ? " · "+source.countedExcludedRows.toLocaleString(locale)+" "+w(locale,"countedOnly") : ""} · {source.tableCount} {t.tables} · SHA-256 {source.sourceSha256.slice(0, 12)}</span>}</div>
    {error && <div className="error-banner" role="alert"><div>{error==="MIGRATION_TEMPLATE_INVALID" ? w(locale,"invalidRecipe") : error==="MIGRATION_TEMPLATE_SAVE_FAILED" ? w(locale,"writeError") : operationErrorMessage(locale, error)}<small>{t.technicalCode}: {error}</small></div>
      <button type="button" onClick={() => setError("")}>{t.close}</button></div>}
    {legacyProductOwnerDiscarded && <div className="exclusion-notice" role="note">{t.legacyProductOwnerDiscarded}</div>}
    {!source ? <main id="migration-content"><PendingReceipt locale={locale} onStage={setTargetStage} run={run}/>
      {targetStage==="review" && <section className="empty-state"><div className="empty-mark" aria-hidden="true"><svg viewBox="0 0 48 48"><path d="M8 10h12l4 5h16v25H8zM8 20h32M24 24v12m-5-5 5 5 5-5" /></svg></div>
      <h2>{t.emptyTitle}</h2><p>{bridge ? t.emptyBody : t.desktopRequired}</p><button type="button" className="primary" disabled={!bridge || busy} onClick={() => void open()}>{t.open}</button></section>}</main>
      : <div className="workspace"><aside className="sidebar" aria-label={t.data}><label className="sidebar-filter">{t.category}<select value={category} onChange={(event) => {
        const group=event.target.value; setCategory(group);
        if(group && table && businessGroup(table)!==group){const next=source.tables.find(x=>businessGroup(x)===group);if(next) chooseTable(next);}
      }}>
        <option value="">{t.allTables}</option>{categories.map((value) => <option key={value} value={value}>{w(locale,value)}</option>)}</select></label>
        <nav className="table-list">{visibleTables.map((entry) => <button type="button" key={entry.name} className={entry.name === activeTable ? "active" : ""}
          aria-current={entry.name === activeTable ? "page" : undefined} disabled={busy} onClick={() => chooseTable(entry)}>
          <span>{entry.name}<small>{w(locale,businessGroup(entry))}</small></span><span className="row-count">{entry.rowCountKnown === false ? "—" : entry.rowCount.toLocaleString(locale)}</span></button>)}</nav>
        <div className="source-fingerprint"><span>{t.sourceHash}</span><code>{source.sourceSha256}</code></div></aside>
        <main id="migration-content" className="main-content" aria-busy={busy}>
          <nav className="section-nav" aria-label={t.title}>{(["data", "rules", "conflicts", "simulation", "destination"] as const).map((key) => <button type="button" key={key}
            aria-current={section === key ? "page" : undefined} className={section === key ? "active" : ""} onClick={() => { setSection(key); if (key === "conflicts") setReviewVisited(true); }}>{t[key]}
            {key === "rules" && <span className="count-badge">{plan?.rules.length ?? 0}</span>}</button>)}</nav>
          {section === "data" && plan && <ScopePanel source={source} plan={plan} locale={locale} disabled={busy || editsLocked}
            onSourceOnlyChange={(name, authorized) => { setPlan(setSourceOnlyTable(plan,name,authorized)); changed(); }}
            openTable={s=>{setCategory("");chooseTable(s);}}/>}
          {section === "data" && table && <section className="panel data-panel" aria-labelledby="data-title"><div className="section-heading"><h2 id="data-title">{table.name}</h2><span>{w(locale,businessGroup(table))}</span>
            {returnToIssues && <button type="button" onClick={goBack}>{returnToIssues==="simulation" ? w(locale,"toSimulation") : t.backToIssues}</button>}</div>
            {table.status === "EXCLUDED" ? <div className="exclusion-notice"><strong>{t.excluded}</strong>
              <p>{migrationExclusionMessage(locale, table.exclusionReason)}</p><p>{t.excludedNotIncident}</p>
              {table.exclusionReason === "AUXILIARY_STOCK" && <p>{t.stockAuxiliaryNote}</p>}
              {table.rowCountKnown === false && <small>{t.excludedCountUnknown}</small>}</div> : <>
              {table.name === "stock" && <p className="primary-stock-notice">{t.primaryStockNote}</p>}
              <form className="data-toolbar" onSubmit={(event) => { event.preventDefault(); setQuery(search); setPage(0); }}><label>{t.search}<input value={search} onChange={(event) => setSearch(event.target.value)} maxLength={1000} /></label>
                <button type="submit" disabled={busy || rowsBusy}>{t.searchAction}</button><label>{t.pageSize}<select value={size} onChange={(event) => { setSize(Number(event.target.value)); setPage(0); }}>
                  {[25, 50, 100, 200].map((value) => <option key={value}>{value}</option>)}</select></label>
                <span className="selection-count">{selected.length} {t.selected}</span><button type="button" disabled={!selected.length} onClick={() => setSelected([])}>{t.clearSelection}</button>
              </form>
              <div className="filter-toolbar"><label>{t.filterField}<select value={filterField} onChange={(event) => setFilterField(event.target.value)}><option value="">{t.none}</option>
                {table.columns.filter((column) => !column.masked).map((column) => <option key={column.name}>{column.name}</option>)}</select></label>
                <label>{t.filterValue}<input value={filterValue} onChange={(event) => setFilterValue(event.target.value)} maxLength={1000} /></label>
                <button type="button" disabled={!filterField || busy || rowsBusy} onClick={() => { setFilters({ [filterField]: filterValue }); setPage(0); }}>{t.applyFilter}</button>
                {rowLookup && <code>{rowLookup}</code>}
                <button type="button" disabled={!Object.keys(filters).length && !rowLookup} onClick={() => { setFilters({}); setRowLookup(undefined); setFilterField(""); setFilterValue(""); setPage(0); }}>{t.clearFilter}</button>
              </div>
              <div className="column-mapping-help"><span>{originalColumns.length} {t.sourceColumns} · {t.allColumnsVisible}</span>
                <p>{table.name === "vale" ? t.voucherStatusNote : table.mappingTargets?.length ? t.columnMappingHelp : table.destination === "HISTORY" ? t.historyMappingHelp : table.destination === "DEBT" ? t.debtMappingHelp : t.protectedMappingHelp}</p>
                <button type="button" disabled={busy || prepared} onClick={() => setSection("rules")}>{t.advancedConversions}</button>
              </div>
              <div className="table-scroll rows-scroll" aria-busy={rowsBusy}><table className="data-table comparison-table" ref={tableElement}><thead><tr>
                <th className="selection-cell"><input type="checkbox" aria-label={t.selectPage} checked={allSelected} onChange={() => setSelected((before) => allSelected ? before.filter((id) => !rowIds.includes(id)) : [...new Set([...before, ...rowIds])])} /></th>
                <th>{t.status}</th>{columns.map((column) => <th key={column.name} aria-sort={sortBy && sortBy === column.sortField ? direction === "ASC" ? "ascending" : "descending" : "none"}>
                  {column.sortField ? <button type="button" className="sort-button" onClick={() => { setSortBy(column.sortField); setDirection(sortBy === column.sortField && direction === "ASC" ? "DESC" : "ASC"); setPage(0); }}>{fieldLabel(column.name)}{sortBy === column.sortField ? direction === "ASC" ? " ↑" : " ↓" : ""}</button> : fieldLabel(column.name)}
                  <small>{t.source} → {t.result}</small>
                  {column.sourceColumn && plan ? <ColumnAttributeSelector locale={locale} column={column.sourceColumn} table={table} rules={plan.rules}
                    disabled={busy || editsLocked || rowsBusy} onChange={mapColumn} /> : <small className="column-protection">{t.resultAttribute}</small>}
                </th>)}</tr></thead><tbody>
                {(rowsPage?.rows ?? []).map((row, index) => <tr key={row.sourceRowId} tabIndex={activeRowId === row.sourceRowId || (!activeRowId && index === 0) ? 0 : -1}
                  className={activeRowId === row.sourceRowId ? "focused-row" : ""} onClick={() => setActiveRowId(row.sourceRowId)}
                  onKeyDown={(event) => {
                    if (event.target !== event.currentTarget) return;
                    if (event.key === " " || event.key === "Enter") { event.preventDefault(); setActiveRowId(row.sourceRowId); if (event.key === " ") toggleRow(row.sourceRowId); }
                    if ((event.key==="PageDown" && (page+1)*size<(rowsPage?.total ?? 0)) || (event.key==="PageUp" && page>0)) {
                      event.preventDefault(); tableFocus.current=true; setPage(page+(event.key==="PageDown"?1:-1)); return;
                    }
                    const next = event.key === "ArrowDown" ? index + 1 : event.key === "ArrowUp" ? index - 1 : -1;
                    const nextRow = rowsPage?.rows[next];
                    if (nextRow) { event.preventDefault(); setActiveRowId(nextRow.sourceRowId); tableElement.current?.tBodies[0]?.rows[next]?.focus(); }
                  }}><td><input type="checkbox" aria-label={`${t.selectRow} ${row.sourceRowId}`} checked={selected.includes(row.sourceRowId)} onChange={() => toggleRow(row.sourceRowId)} /></td>
                  <td><span className={row.issues.length ? "state-warning" : row.changes.length ? "state-changed" : "state-neutral"}>{row.issues.length ? `${row.issues.length} ${t.conflicts}` : row.changes.length ? `${row.changes.length} ${t.changes}` : t.noChanges}</span></td>
                  {columns.map((column) => <td key={column.name}>{column.sourceColumn?.masked ? <span>{t.masked}</span> : <>
                    <span>{displayValue(previewBefore(row, column.name))}</span>
                    {displayValue(previewBefore(row, column.name)) !== displayValue(row.result[column.name]) && <strong className="changed-value">→ {displayValue(row.result[column.name])}</strong>}</>}</td>)}</tr>)}
              </tbody></table>{!rowsBusy && rowsPage?.rows.length === 0 && <p className="empty-small">{t.noRows}</p>}</div>
              <div className="pagination"><span>{(rowsPage?.total ?? table.rowCount).toLocaleString(locale)} {t.rows}</span><button type="button" disabled={page === 0 || rowsBusy || busy} onClick={() => setPage(page - 1)}>{t.previous}</button>
                <span>{t.page} {page + 1} / {Math.max(1, Math.ceil((rowsPage?.total ?? 0) / size))}</span><button type="button" disabled={(page + 1) * size >= (rowsPage?.total ?? 0) || rowsBusy || busy} onClick={() => setPage(page + 1)}>{t.next}</button></div>
              {activeRow && <div className="record-detail"><h3>{t.detail} · {activeRow.sourceRowId}</h3>
                {plan && <AddressFieldOmissions locale={locale} plan={plan} table={table.name} row={activeRow} disabled={busy || editsLocked || rowsBusy} onChange={p => {setPlan(p); changed();}} />}
                <div className="detail-table-scroll"><table className="data-table"><thead><tr><th>{t.field}</th><th>{t.source}</th><th>{t.result}</th></tr></thead><tbody>
                {[...new Set([...Object.keys(activeRow.source), ...Object.keys(activeRow.result)])].map((field) => <tr key={field}><th>{fieldLabel(field)}</th><td>{originalColumns.some(c => c.name === field && c.masked) ? t.masked : displayValue(previewBefore(activeRow, field))}</td><td className={displayValue(previewBefore(activeRow, field)) !== displayValue(activeRow.result[field]) ? "changed-value" : ""}>{originalColumns.some(c => c.name === field && c.masked) ? t.masked : displayValue(activeRow.result[field])}</td></tr>)}
              </tbody></table></div>{activeRow.issues.map((issue, index) => <p key={`${issue.code}-${index}`} className="issue-line">{issue.field}: {issue.code}</p>)}</div>}
            </>}
          </section>}
          {section === "rules" && table?.status === "EXCLUDED" && <section className="panel exclusion-notice"><strong>{t.excluded}</strong><p>{migrationExclusionMessage(locale, table.exclusionReason)}</p></section>}
          {section === "rules" && plan && <RecipePanel key={source.sessionId} source={source} plan={plan} locale={locale} disabled={busy || editsLocked} run={run} onApply={p=>{setPlan(p);changed();}}/>}
          {section === "rules" && table?.name === "cliente" && table.status !== "EXCLUDED" && plan &&
            <CustomerDefaultCountry locale={locale} plan={plan} disabled={busy || editsLocked}
              onChange={country => { setPlan(setCustomerDefaultCountry(plan, country)); changed(); }} />}
          {section === "rules" && table?.name === "articulo" && table.status !== "EXCLUDED" && plan &&
            <OpenPriceBootstrap locale={locale} row={activeRow ?? null} plan={plan} disabled={busy || editsLocked || rowsBusy} onChange={p=>{setPlan(p);changed();}} />}
          {section === "rules" && table?.status !== "EXCLUDED" && table && plan && <RuleEditor locale={locale} table={table} selected={selected} query={query} filters={filters} filteredCount={rowsBusy ? undefined : rowsPage?.total} sourceRowId={rowLookup} rules={plan.rules} disabled={busy || editsLocked || rowsBusy}
            onAdd={(rule) => { setPlan({ ...plan, rules: [...plan.rules, rule] }); changed(); }} onRemove={(id) => { setPlan({ ...plan, rules: plan.rules.filter((rule) => rule.id !== id) }); changed(); }} />}
          {reviewVisited && plan && bridge && <div hidden={section !== "conflicts"}><PartyReviewWork key={`${source.sessionId}:${reviewEpoch}`} locale={locale} plan={plan} bridge={bridge} disabled={busy || editsLocked} dirty={dirty}
            onApply={applyPartyReview} onSave={savePlan} onDraftChange={setReviewDrafts} /></div>}
          {(section === "conflicts" || returnToIssues==="conflicts") && resolution && <div hidden={section!=="conflicts"}><ConflictEditor locale={locale} value={resolution} disabled={busy || editsLocked}
            section={conflictSection} onSectionChange={setConflictSection} onLocate={locateSource}
            onViewVouchers={source.tables.some(entry => entry.name === "vale" && entry.status === "AVAILABLE") ? () => {
              const vouchers = source.tables.find(entry => entry.name === "vale" && entry.status === "AVAILABLE");
              if (!vouchers) return;
              returnFocus.current = document.activeElement as HTMLElement;
              chooseTable(vouchers); setCategory(""); setReturnToIssues("conflicts"); setSection("data");
            } : undefined}
            onChange={(value) => { setResolution(value); changed(); }} /></div>}
          {section === "conflicts" && !resolution && <section className="panel"><p>{t.noData}</p><button type="button" disabled={busy || !plan} onClick={() => void run(async () => { if (bridge && plan) setResolution(await bridge.command<MigrationResolution>("RESOLUTIONS", { plan })); })}>{t.conflicts}</button></section>}
          {(section === "simulation" || returnToIssues==="simulation") && <section hidden={section!=="simulation"} className="panel"><div className="section-heading"><div><h2>{t.simulation}</h2><p>{t.simulationHelp}</p></div><button type="button" className="primary" disabled={busy || prepared || !plan} onClick={() => void simulate()}>{t.simulate}</button></div>
            {plan && <DebtEvidencePanel key={source.sessionId} locale={locale} plan={plan} disabled={busy || editsLocked} run={run} apply={p=>{setPlan(p);changed();}}/>}
            {!simulation ? <p className="empty-small">{t.noSimulation}</p> : <>{simulationPreview && <p className="exclusion-notice" role="note">{t.incompleteSimulationPreview}</p>}<p className={simulation.accepted === true && !simulationPreview ? "result-ok" : "result-blocked"}>{simulation.accepted === true && !simulationPreview ? t.simulationOk : t.simulationBlocked}</p>
              <dl className="reconciliation-summary"><div><dt>{t.rows}</dt><dd>{simulation.counts.rows.toLocaleString(locale)}</dd></div><div><dt>{t.changed}</dt><dd>{simulation.counts.changed.toLocaleString(locale)}</dd></div>
                <div><dt>{t.blockedRows}</dt><dd>{simulation.counts.blocked.toLocaleString(locale)}</dd></div>
                <div><dt>{t.validationBlocking}</dt><dd>{(simulation.validationBlocking ?? 0).toLocaleString(locale)}</dd></div>
                <div><dt>{t.pendingResolutions}</dt><dd>{(simulation.pendingResolutions ?? 0).toLocaleString(locale)}</dd></div>
                {plan?.conversions?.customerDefaultCountry && simulation.conversionImpacts?.customerDefaultCountry?.country === plan.conversions.customerDefaultCountry &&
                  <div><dt>{t.customerDefaultCountryImpact}</dt><dd>{simulation.conversionImpacts.customerDefaultCountry.customers.toLocaleString(locale)}</dd></div>}
                <div><dt>{t.warnings}</dt><dd>{simulation.counts.warnings.toLocaleString(locale)}</dd></div><div><dt>{t.loyalty}</dt><dd>{simulation.loyaltyTotal} EUR</dd></div></dl>
              {simulation.sourceOnlyParties?.status === "SOLO_ORIGEN" && <div role="note" className="source-only-authorization">
                <strong>{w(locale,"sourceOnlyPartiesSimulated")}</strong>
                <dl className="reconciliation-summary"><div><dt>{w(locale,"customers")}</dt><dd>{simulation.sourceOnlyParties.customers.toLocaleString(locale)}</dd></div>
                  <div><dt>{w(locale,"suppliers")}</dt><dd>{simulation.sourceOnlyParties.suppliers.toLocaleString(locale)}</dd></div>
                  <div><dt>{w(locale,"productSupplierLinks")}</dt><dd>{simulation.sourceOnlyParties.productSupplierLinks.toLocaleString(locale)}</dd></div></dl>
              </div>}
              {plan && <SimulationWork locale={locale} simulation={simulation} source={source} plan={plan} locate={locateIssue} resolve={(route,name)=>{
                const next=source.tables.find(s=>s.name===name);
                if(next){ chooseTable(next);setCategory(""); }
                if(route==="conflicts") setConflictSection(name==="proveedor"?"suppliers":name==="vale"?"vouchers":name==="articulo"?"products":"clients");
                if(route==="conflicts") setReviewVisited(true);
                setSection(route);
              }}/>}
              <p className="plan-fingerprint">SHA-256: <code>{simulation.planSha256}</code></p></>}
          </section>}
          {plan && <div hidden={section !== "destination"}><TargetPanel key={source.sessionId} locale={locale} plan={plan} resolution={resolution} busy={busy} prepared={prepared}
            onPrepared={setPrepared} onStageChange={setTargetStage} onRun={run} onCompleted={() => { setDirty(false); setSaved(false); setTargetStage("confirmed"); }} /></div>}
        </main></div>}
  </div>;
}
