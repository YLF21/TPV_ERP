import type { LocaleCode, TerminalContext, UserSession } from "@tpverp/app-common";
import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import {
  exportMigrationHistoryExcel,
  loadMigrationHistoryDetail,
  loadMigrationHistoryDocuments,
  loadMigrationHistoryTotals,
  saveMigrationHistoryExcel,
  type MigrationHistoryCategory,
  type MigrationHistoryDetail,
  type MigrationHistoryDocument,
  type MigrationHistoryFilters,
  type MigrationHistoryPage,
  type MigrationHistoryTotals,
} from "./migrationHistoryApi";
import { canReadOpeningDebts, OpeningDebtsPanel } from "./OpeningDebtsPanel";
import "./MigrationHistoryScreen.css";

type Translator = (key: string) => string;
type Props = { locale: LocaleCode; session: UserSession; terminalContext?: TerminalContext; t: Translator };
type ExportState = "idle" | "working" | "success" | "error";

function emptyFilters(category: MigrationHistoryCategory): MigrationHistoryFilters {
  return { category, dateFrom: "", dateTo: "", query: "", product: "" };
}

export function readableMigrationHistoryCategories(session: UserSession): MigrationHistoryCategory[] {
  if (session.permissions.includes("ADMIN")) return ["VENTA", "COMPRA"];
  if (!session.permissions.includes("APP_GESTION_ACCESS")) return [];
  const categories: MigrationHistoryCategory[] = [];
  if (session.permissions.includes("GESTION_VENTAS")
    || session.permissions.includes("GESTION_CUENTAS")) {
    categories.push("VENTA");
  }
  if (session.permissions.includes("GESTION_PRODUCTO")
    || session.permissions.includes("GESTION_ALMACEN")
    || session.permissions.includes("GESTION_CUENTAS")) {
    categories.push("COMPRA");
  }
  return categories;
}

export function canReadMigrationHistory(session: UserSession) {
  return readableMigrationHistoryCategories(session).length > 0
    || (session.permissions.includes("APP_GESTION_ACCESS") && canReadOpeningDebts(session));
}

export function MigrationHistoryScreen({ locale, session, terminalContext, t }: Props) {
  const token = session.accessToken;
  const readableCategories = readableMigrationHistoryCategories(session);
  const initialCategory = readableCategories[0] ?? "VENTA";
  const [view, setView] = useState<"history" | "debts">(readableCategories.length ? "history" : "debts");
  const [draft, setDraft] = useState<MigrationHistoryFilters>(() => emptyFilters(initialCategory));
  const [filters, setFilters] = useState<MigrationHistoryFilters>(() => emptyFilters(initialCategory));
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<MigrationHistoryPage | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<MigrationHistoryDetail | null>(null);
  const [totals, setTotals] = useState<MigrationHistoryTotals | null>(null);
  const [totalsLoading, setTotalsLoading] = useState(false);
  const [totalsError, setTotalsError] = useState(false);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(false);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState(false);
  const [reload, setReload] = useState(0);
  const [detailReload, setDetailReload] = useState(0);
  const [exportState, setExportState] = useState<ExportState>("idle");
  const listGeneration = useRef(0);
  const detailGeneration = useRef(0);
  const totalsGeneration = useRef(0);

  useEffect(() => {
    if (view !== "history") return;
    const generation = ++listGeneration.current;
    setLoading(true);
    setLoadError(false);
    setSelectedId(null);
    setDetail(null);
    setDetailError(false);
    void loadMigrationHistoryDocuments(filters, page, token)
      .then((loaded) => {
        if (listGeneration.current !== generation) return;
        setResult(loaded);
        setSelectedId(loaded.items[0]?.id ?? null);
      })
      .catch(() => {
        if (listGeneration.current !== generation) return;
        setResult(null);
        setLoadError(true);
      })
      .finally(() => {
        if (listGeneration.current === generation) setLoading(false);
      });
  }, [filters, page, reload, token, view]);

  useEffect(() => {
    if (view !== "history") return;
    const generation = ++totalsGeneration.current;
    setTotals(null);
    setTotalsError(false);
    if (filters.category !== "VENTA") {
      setTotalsLoading(false);
      return;
    }
    setTotalsLoading(true);
    void loadMigrationHistoryTotals(filters, token)
      .then((loaded) => { if (totalsGeneration.current === generation) setTotals(loaded); })
      .catch(() => { if (totalsGeneration.current === generation) setTotalsError(true); })
      .finally(() => { if (totalsGeneration.current === generation) setTotalsLoading(false); });
  }, [filters, reload, token, view]);

  useEffect(() => {
    if (view !== "history") return;
    const generation = ++detailGeneration.current;
    if (!selectedId) {
      setDetail(null);
      setDetailLoading(false);
      setDetailError(false);
      return;
    }
    setDetail(null);
    setDetailLoading(true);
    setDetailError(false);
    void loadMigrationHistoryDetail(selectedId, token)
      .then((loaded) => {
        if (detailGeneration.current === generation) setDetail(loaded);
      })
      .catch(() => {
        if (detailGeneration.current === generation) setDetailError(true);
      })
      .finally(() => {
        if (detailGeneration.current === generation) setDetailLoading(false);
      });
  }, [detailReload, selectedId, token, view]);

  const localeTag = locale === "zh" ? "zh-CN" : locale === "en" ? "en-GB" : "es-ES";
  const dateFormatter = useMemo(() => new Intl.DateTimeFormat(localeTag, {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }), [localeTag]);
  const moneyFormatter = useMemo(() => new Intl.NumberFormat(localeTag, {
    style: "currency",
    currency: "EUR",
  }), [localeTag]);
  const quantityFormatter = useMemo(() => new Intl.NumberFormat(localeTag, {
    minimumFractionDigits: 0,
    maximumFractionDigits: 3,
  }), [localeTag]);
  const rangeInvalid = Boolean(draft.dateFrom && draft.dateTo && draft.dateFrom > draft.dateTo);
  const totalPages = result?.totalPages ?? 0;
  const partyLabel = filters.category === "VENTA"
    ? t("migrationHistory.customer")
    : t("migrationHistory.supplier");

  function selectCategory(category: MigrationHistoryCategory) {
    if (filters.category === category) return;
    setDraft((current) => ({ ...current, category }));
    setFilters((current) => ({ ...current, category }));
    setPage(0);
    setExportState("idle");
  }

  function applyFilters(event: FormEvent) {
    event.preventDefault();
    if (rangeInvalid) return;
    setFilters(normalizeFilters(draft));
    setPage(0);
    setExportState("idle");
  }

  function clearFilters() {
    const next = emptyFilters(filters.category);
    setDraft(next);
    setFilters(next);
    setPage(0);
    setExportState("idle");
  }

  async function exportExcel() {
    if (exportState === "working" || !result?.totalElements) return;
    setExportState("working");
    try {
      const bytes = await exportMigrationHistoryExcel(filters, locale, token);
      const saved = await saveMigrationHistoryExcel(bytes);
      setExportState(saved ? "success" : "idle");
    } catch {
      setExportState("error");
    }
  }

  function formatDate(value: string) {
    const date = new Date(`${value}T00:00:00`);
    return Number.isNaN(date.getTime()) ? value : dateFormatter.format(date);
  }

  function formatMoney(value: number | string | null) {
    if (value === null) return "—";
    if (typeof value === "number") return moneyFormatter.format(value);
    if (!/^-?\d+(?:\.\d+)?$/.test(value)) return value;
    const [integer, fraction] = value.split(".");
    const grouped = integer.replace(/\B(?=(\d{3})+(?!\d))/g, locale === "es" ? "." : ",");
    return `${grouped}${fraction === undefined ? "" : `${locale === "es" ? "," : "."}${fraction}`} €`;
  }

  return (
    <section className="gestion-workspace migration-history-workspace">
      <header className="gestion-dashboard-toolbar migration-history-header">
        <div>
          <span className="gestion-eyebrow">{t("migrationHistory.eyebrow")}</span>
          <h2>{t("migrationHistory.title")}</h2>
          <p>{t(view === "history" ? "migrationHistory.subtitle" : "migrationHistory.openingDebtsHelp")}</p>
        </div>
        {view === "history" && <div className="migration-history-header-actions">
          <button type="button" onClick={() => setReload((current) => current + 1)} disabled={loading}>
            {t("common.refresh")}
          </button>
          <button
            type="button"
            className="primary"
            onClick={() => void exportExcel()}
            disabled={loading || exportState === "working" || !result?.totalElements}
          >
            {exportState === "working" ? t("migrationHistory.exporting") : t("migrationHistory.exportExcel")}
          </button>
        </div>}
      </header>

      <div className="migration-history-tabs" role="tablist" aria-label={t("migrationHistory.category") }>
        {readableCategories.includes("VENTA") && (
          <button
            type="button"
            role="tab"
            aria-selected={view === "history" && filters.category === "VENTA"}
            className={view === "history" && filters.category === "VENTA" ? "active" : ""}
            onClick={() => { setView("history"); selectCategory("VENTA"); }}
          >
            {t("migrationHistory.sales")}
          </button>
        )}
        {readableCategories.includes("COMPRA") && (
          <button
            type="button"
            role="tab"
            aria-selected={view === "history" && filters.category === "COMPRA"}
            className={view === "history" && filters.category === "COMPRA" ? "active" : ""}
            onClick={() => { setView("history"); selectCategory("COMPRA"); }}
          >
            {t("migrationHistory.purchases")}
          </button>
        )}
        {canReadOpeningDebts(session) && <button type="button" role="tab" aria-selected={view === "debts"}
          className={view === "debts" ? "active" : ""} onClick={() => setView("debts")}>{t("migrationHistory.openingDebts")}</button>}
      </div>

      {view === "history" && <>
      <form className="migration-history-filters" onSubmit={applyFilters}>
        <label>
          <span>{t("migrationHistory.dateFrom")}</span>
          <input
            type="date"
            value={draft.dateFrom}
            max={draft.dateTo || undefined}
            onChange={(event) => setDraft({ ...draft, dateFrom: event.target.value })}
          />
        </label>
        <label>
          <span>{t("migrationHistory.dateTo")}</span>
          <input
            type="date"
            value={draft.dateTo}
            min={draft.dateFrom || undefined}
            onChange={(event) => setDraft({ ...draft, dateTo: event.target.value })}
          />
        </label>
        <label className="migration-history-filter-wide">
          <span>{t("migrationHistory.generalSearch")}</span>
          <input
            type="search"
            value={draft.query}
            placeholder={t("migrationHistory.generalSearchPlaceholder")}
            onChange={(event) => setDraft({ ...draft, query: event.target.value })}
          />
        </label>
        <label className="migration-history-filter-wide">
          <span>{t("migrationHistory.productSearch")}</span>
          <input
            type="search"
            value={draft.product}
            placeholder={t("migrationHistory.productSearchPlaceholder")}
            onChange={(event) => setDraft({ ...draft, product: event.target.value })}
          />
        </label>
        <div className="migration-history-filter-actions">
          <button type="button" onClick={clearFilters}>{t("migrationHistory.clear")}</button>
          <button type="submit" className="primary" disabled={rangeInvalid}>{t("migrationHistory.apply")}</button>
        </div>
        {rangeInvalid && <p className="migration-history-filter-error" role="alert">{t("migrationHistory.invalidRange")}</p>}
      </form>

      <div className="migration-history-summary-area"><div className="migration-history-status-row">
        <strong>{t("migrationHistory.resultCount").replace("{count}", String(result?.totalElements ?? 0))}</strong>
        <span aria-live="polite">
          {exportState === "success" && t("migrationHistory.exportSuccess")}
          {exportState === "error" && t("migrationHistory.exportError")}
        </span>
      </div>

      {filters.category === "VENTA" && (
        <div className="migration-history-sales-total" aria-live="polite">
          <span>{t("migrationHistory.historicalSalesTotal")}</span>
          <strong>{totalsLoading ? t("common.loading") : totalsError ? t("migrationHistory.totalError") : formatMoney(totals?.total ?? null)}</strong>
          {totals && <small>{t("migrationHistory.countedDocuments").replace("{count}", String(totals.countedDocuments))}</small>}
        </div>
      )}
      </div>

      <div className="migration-history-content">
        <section className="migration-history-list" aria-label={t("migrationHistory.documents") }>
          <div className="migration-history-table" role="table" aria-rowcount={result?.items.length ?? 0}>
            <div className="migration-history-row head" role="row">
              <span role="columnheader">{t("migrationHistory.date")}</span>
              <span role="columnheader">{t("migrationHistory.document")}</span>
              <span role="columnheader">{partyLabel}</span>
              <span role="columnheader">{t("migrationHistory.total")}</span>
            </div>
            <div className="migration-history-table-body">
              {result?.items.map((document) => (
                <DocumentRow
                  key={document.id}
                  document={document}
                  selected={selectedId === document.id}
                  formatDate={formatDate}
                  formatMoney={formatMoney}
                  t={t}
                  onSelect={setSelectedId}
                />
              ))}
              {loading && <div className="migration-history-state">{t("common.loading")}</div>}
              {!loading && loadError && (
                <div className="migration-history-state error">
                  <span>{t("migrationHistory.loadError")}</span>
                  <button type="button" onClick={() => setReload((current) => current + 1)}>{t("migrationHistory.retry")}</button>
                </div>
              )}
              {!loading && !loadError && result?.items.length === 0 && (
                <div className="migration-history-state">{t("migrationHistory.empty")}</div>
              )}
            </div>
          </div>
          <footer className="migration-history-pagination">
            <button type="button" onClick={() => setPage((current) => Math.max(0, current - 1))} disabled={loading || page === 0}>
              {t("migrationHistory.previous")}
            </button>
            <span>{t("migrationHistory.page").replace("{page}", String(page + 1)).replace("{pages}", String(Math.max(totalPages, 1)))}</span>
            <button type="button" onClick={() => setPage((current) => current + 1)} disabled={loading || totalPages === 0 || page + 1 >= totalPages}>
              {t("migrationHistory.next")}
            </button>
          </footer>
        </section>

        <aside className="migration-history-detail" aria-label={t("migrationHistory.detail") }>
          {detailLoading && <div className="migration-history-detail-state">{t("migrationHistory.loadingDetail")}</div>}
          {!detailLoading && detailError && (
            <div className="migration-history-detail-state error">
              <span>{t("migrationHistory.detailError")}</span>
              <button type="button" onClick={() => setDetailReload((current) => current + 1)}>{t("migrationHistory.retry")}</button>
            </div>
          )}
          {!detailLoading && !detailError && detail && (
            <>
              <header className="migration-history-detail-header">
                <div>
                  <span className="gestion-eyebrow">{t("migrationHistory.detail")}</span>
                  <h3>{documentLabel(detail.document, t)}</h3>
                  {detail.document.cancelled && <strong className="migration-history-cancelled">{t("migrationHistory.cancelled")}</strong>}
                </div>
                <strong className="migration-history-detail-total">{formatMoney(detail.document.total)}</strong>
              </header>
              <dl className="migration-history-detail-summary">
                <div><dt>{t("migrationHistory.date")}</dt><dd>{formatDate(detail.document.date)}</dd></div>
                <div><dt>{partyLabel}</dt><dd>{detail.document.partyName || t("migrationHistory.noParty")}</dd></div>
              </dl>
              <div className="migration-history-lines">
                <table>
                  <thead>
                    <tr>
                      <th>{t("migrationHistory.productCode")}</th>
                      <th>{t("migrationHistory.product")}</th>
                      <th>{t("migrationHistory.quantity")}</th>
                      <th>{t("migrationHistory.lineTotal")}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {detail.lines.map((line) => (
                      <tr key={line.position}>
                        <td><strong>{line.code || "—"}</strong></td>
                        <td>{line.name || t("migrationHistory.unnamedProduct")}</td>
                        <td>{line.quantity === null ? "—" : typeof line.quantity === "string" ? line.quantity : quantityFormatter.format(line.quantity)}</td>
                        <td><strong>{formatMoney(line.total)}</strong></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                {detail.lines.length === 0 && <div className="migration-history-lines-empty">{t("migrationHistory.emptyLines")}</div>}
              </div>
              {(detail.taxes?.length ?? 0) > 0 && <div className="migration-history-taxes">
                <h4>{t("migrationHistory.taxBreakdown")}</h4>
                <table><thead><tr><th>{t("migrationHistory.taxRate")}</th><th>{t("migrationHistory.surchargeRate")}</th>
                  <th>{t("migrationHistory.taxableBase")}</th><th>{t("migrationHistory.taxAmount")}</th>
                  <th>{t("migrationHistory.surchargeAmount")}</th><th>{t("migrationHistory.subtotal")}</th></tr></thead>
                  <tbody>{detail.taxes?.map((tax, index) => <tr key={index}>
                    <td>{tax.IVA ?? "—"}</td><td>{tax.REQ ?? "—"}</td><td>{tax.BaseImponible ?? "—"}</td>
                    <td>{tax.ImporteIVA ?? "—"}</td><td>{tax.ImporteREQ ?? "—"}</td><td>{tax.SubTotal ?? "—"}</td>
                  </tr>)}</tbody></table>
              </div>}
            </>
          )}
          {!detailLoading && !detailError && !detail && !loading && (
            <div className="migration-history-detail-state">{t("migrationHistory.selectDocument")}</div>
          )}
        </aside>
      </div>
      </>}
      {view === "debts" && <OpeningDebtsPanel locale={locale} session={session} terminalContext={terminalContext} t={t} />}
    </section>
  );
}

function DocumentRow({
  document,
  selected,
  formatDate,
  formatMoney,
  t,
  onSelect,
}: {
  document: MigrationHistoryDocument;
  selected: boolean;
  formatDate: (value: string) => string;
  formatMoney: (value: number | string | null) => string;
  t: Translator;
  onSelect: (id: string) => void;
}) {
  return (
    <button
      type="button"
      className={`migration-history-row document ${selected ? "selected" : ""}`}
      role="row"
      aria-selected={selected}
      onClick={() => onSelect(document.id)}
    >
      <span role="cell">{formatDate(document.date)}</span>
      <span role="cell" className="migration-history-document-cell">
        <strong>{document.number || t("migrationHistory.documentWithoutNumber")}</strong>
        {document.cancelled && <em>{t("migrationHistory.cancelled")}</em>}
      </span>
      <span role="cell">{document.partyName || t("migrationHistory.noParty")}</span>
      <span role="cell" className="migration-history-money">{formatMoney(document.total)}</span>
    </button>
  );
}

function normalizeFilters(filters: MigrationHistoryFilters): MigrationHistoryFilters {
  return {
    ...filters,
    query: filters.query.trim(),
    product: filters.product.trim(),
  };
}

function documentLabel(document: MigrationHistoryDocument, t: Translator) {
  return document.number
    ? document.number
    : t("migrationHistory.documentWithoutNumber");
}
