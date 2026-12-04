import { useEffect, useRef, useState } from "react";
import { ApiError, classifyApiFailure } from "../api/client";
import { createTranslator } from "../i18n/LocalizedMessages";
import type { LocaleCode } from "../types";
import { activateModalFocusTrap, type ModalFocusRoot } from "./modalFocusTrap";
import { exportMigratedReport, type MigratedReportCategory, type MigratedReportExportFilters } from "./migratedReportExportApi";
import "./MigratedReportExportDialog.css";

type Props = {
  category: MigratedReportCategory;
  locale: LocaleCode;
  token: string;
  onClose: () => void;
  onReady: (blob: Blob) => void;
  returnFocusTo?: HTMLElement | null;
};

const emptyFilters: MigratedReportExportFilters = { dateFrom: "", dateTo: "", query: "", product: "" };

export function MigratedReportExportDialog({ category, locale, token, onClose, onReady, returnFocusTo }: Props) {
  const t = createTranslator(locale);
  const [filters, setFilters] = useState(emptyFilters);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const overlayRef = useRef<HTMLDivElement>(null);
  const abortRef = useRef<AbortController | null>(null);
  const busyRef = useRef(false);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  const returnFocusRef = useRef(returnFocusTo);
  returnFocusRef.current = returnFocusTo;
  const restoreTriggerRef = useRef(false);

  useEffect(() => {
    const overlay = overlayRef.current;
    if (!overlay) return;
    const release = activateModalFocusTrap(overlay as unknown as ModalFocusRoot, document, { restoreFocus: true });
    overlay.querySelector<HTMLInputElement>("input")?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault();
        event.stopImmediatePropagation();
        restoreTriggerRef.current = true;
        abortRef.current?.abort();
        onCloseRef.current();
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => {
      abortRef.current?.abort();
      release();
      window.removeEventListener("keydown", onKey, true);
      if (restoreTriggerRef.current) queueMicrotask(() => {
        const target = returnFocusRef.current;
        if (target?.isConnected) target.focus();
      });
    };
  }, []);

  function close() {
    restoreTriggerRef.current = true;
    abortRef.current?.abort();
    onClose();
  }

  function update(key: keyof MigratedReportExportFilters, value: string) {
    setFilters((current) => ({ ...current, [key]: value }));
    setError("");
  }

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (busyRef.current) return;
    if (filters.dateFrom && filters.dateTo && filters.dateTo < filters.dateFrom) {
      setError(t("migratedReportExport.dateError"));
      return;
    }
    busyRef.current = true;
    setBusy(true);
    setError("");
    const controller = new AbortController();
    abortRef.current = controller;
    try {
      const blob = await exportMigratedReport(category, locale, filters, token, controller.signal);
      if (!controller.signal.aborted) onReady(blob);
    } catch (reason) {
      if (!controller.signal.aborted) setError(t(classifyApiFailure(reason) === "forbidden"
        ? "migratedReportExport.forbidden" : "migratedReportExport.error")
        + (reason instanceof ApiError && reason.traceId ? ` (Ref: ${reason.traceId})` : ""));
    } finally {
      if (!controller.signal.aborted) { busyRef.current = false; setBusy(false); }
    }
  }

  const set = (key: keyof MigratedReportExportFilters) => (event: React.ChangeEvent<HTMLInputElement>) => update(key, event.target.value);
  return <div ref={overlayRef} className="migrated-report-export-overlay" role="presentation">
    <section className="migrated-report-export-dialog" role="dialog" aria-modal="true" aria-labelledby="migrated-report-export-title" aria-describedby="migrated-report-export-description">
      <header><h2 id="migrated-report-export-title">{t("migratedReportExport.title")}</h2><button type="button" aria-label={t("common.close")} onClick={close}>×</button></header>
      <form onSubmit={(event) => void submit(event)}>
        <p className="migrated-report-export-scope">{t(category === "VENTA" ? "migratedReportExport.scopeSales" : "migratedReportExport.scopePurchases")}</p>
        <p id="migrated-report-export-description">{t("migratedReportExport.description")}</p>
        <div className="migrated-report-export-fields">
          <label>{t("migratedReportExport.from")}<input type="date" value={filters.dateFrom} onChange={set("dateFrom")} /></label>
          <label>{t("migratedReportExport.to")}<input type="date" value={filters.dateTo} onChange={set("dateTo")} /></label>
          <label>{t("migratedReportExport.query")}<input type="text" maxLength={200} value={filters.query} onChange={set("query")} /></label>
          <label>{t("migratedReportExport.product")}<input type="text" maxLength={255} value={filters.product} onChange={set("product")} /></label>
        </div>
        <p className="migrated-report-export-hint">{t("migratedReportExport.allDates")}</p>
        {error && <p role="alert" className="migrated-report-export-error">{error}</p>}
        <footer><button type="button" onClick={close}>{t("common.cancel")}</button><button type="submit" disabled={busy || !token}>{t(busy ? "migratedReportExport.exporting" : "migratedReportExport.export")}</button></footer>
      </form>
    </section>
  </div>;
}
