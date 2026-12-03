import { useEffect, useRef, useState } from "react";
import { apiRequest } from "../api/client";
import { localeTag } from "../money";
import type { LocaleCode } from "../types";
import { DialogDismissButton } from "./DialogDismissButton";
import { WindowCloseButton } from "./WindowCloseButton";
import "./MigratedDocumentDetailDialog.css";

export type MigratedDocumentDetail = {
  document: {
    id: string;
    number: string | null;
    date: string | null;
    partyName: string | null;
    total: number | string | null;
  };
  lines: Array<{
    position: number;
    code: string | null;
    name: string | null;
    quantity: number | string | null;
    unitPrice: number | string | null;
    total: number | string | null;
  }>;
};

type Request = <T>(path: string, options?: { token?: string }) => Promise<T>;

type Props = {
  documentId: string;
  locale: LocaleCode;
  token?: string;
  onClose: () => void;
  request?: Request;
  partyKind?: "customer" | "supplier";
};

const labels = {
  es: { title: "Documento migrado", badge: "Migrado", readOnly: "Consulta de solo lectura · no disponible para operaciones ni duplicados fiscales", number: "Número original", customer: "Cliente", supplier: "Proveedor", date: "Fecha", lines: "Líneas", code: "Código", name: "Producto", quantity: "Cantidad", unitPrice: "Precio", subtotal: "Subtotal", total: "Total", loading: "Cargando detalle...", error: "No se pudo cargar el documento migrado.", retry: "Reintentar", empty: "Sin líneas", close: "Cerrar" },
  en: { title: "Migrated document", badge: "Migrated", readOnly: "Read-only history · unavailable for operations or fiscal duplicates", number: "Original number", customer: "Customer", supplier: "Supplier", date: "Date", lines: "Lines", code: "Code", name: "Product", quantity: "Quantity", unitPrice: "Price", subtotal: "Subtotal", total: "Total", loading: "Loading detail...", error: "The migrated document could not be loaded.", retry: "Retry", empty: "No lines", close: "Close" },
  zh: { title: "迁移单据", badge: "已迁移", readOnly: "只读历史记录 · 不可操作或打印税务副本", number: "原始编号", customer: "客户", supplier: "供应商", date: "日期", lines: "明细", code: "编码", name: "商品", quantity: "数量", unitPrice: "价格", subtotal: "小计", total: "总计", loading: "正在加载详情...", error: "无法加载迁移单据。", retry: "重试", empty: "无明细", close: "关闭" }
} as const;

export function migratedLabel(locale: LocaleCode) {
  return labels[locale]?.badge ?? labels.es.badge;
}

export function formatMigratedValue(value: number | string | null | undefined, locale: LocaleCode, money = false) {
  if (value === null || value === undefined || value === "") return "—";
  const text = typeof value === "number" ? String(value) : value;
  if (!/^-?\d+(?:\.\d+)?$/.test(text)) return text;
  const [whole, fraction] = text.split(".");
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, locale === "es" ? "." : ",");
  return `${grouped}${fraction === undefined ? "" : `${locale === "es" ? "," : "."}${fraction}`}${money ? " €" : ""}`;
}

function displayDate(value: string | null, locale: LocaleCode) {
  if (!value) return "—";
  const date = new Date(`${value}T00:00:00`);
  return Number.isNaN(date.getTime()) ? value : new Intl.DateTimeFormat(localeTag(locale)).format(date);
}

export function MigratedDocumentDetailDialog({ documentId, locale, token, onClose, request = apiRequest, partyKind = "customer" }: Props) {
  const t = labels[locale] ?? labels.es;
  const [detail, setDetail] = useState<MigratedDocumentDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(false);
  const [reload, setReload] = useState(0);
  const overlayRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(false);
    setDetail(null);
    const path = partyKind === "supplier" ? "/document-reports/warehouse-inputs/migrated" : "/document-reports/migrated";
    void request<MigratedDocumentDetail>(`${path}/${encodeURIComponent(documentId)}`, { token })
      .then((value) => { if (active) setDetail(value); })
      .catch(() => { if (active) setError(true); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [documentId, partyKind, request, reload, token]);

  useEffect(() => {
    overlayRef.current?.querySelector<HTMLButtonElement>("button")?.focus();
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault();
        event.stopPropagation();
        onClose();
      }
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
  }, [onClose]);

  return <div ref={overlayRef} className="document-activity-overlay" role="dialog" aria-modal="true"
    aria-labelledby="migrated-document-detail-title"
    onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
    <section className="document-activity-dialog migrated-document-detail">
      <header>
        <div>
          <span className="migrated-document-badge">{t.badge}</span>
          <h2 id="migrated-document-detail-title">{t.title}</h2>
        </div>
        <WindowCloseButton type="button" aria-label={t.close} onClick={onClose}>×</WindowCloseButton>
      </header>
      <p className="migrated-document-readonly">{t.readOnly}</p>
      <div className="migrated-document-content">
      {loading && <p role="status">{t.loading}</p>}
      {error && <div role="alert" className="migrated-document-error">{t.error} <button type="button" onClick={() => setReload((value) => value + 1)}>{t.retry}</button></div>}
      {detail && <>
        <dl className="document-activity-summary migrated-document-summary">
          <div><dt>{t.number}</dt><dd>{detail.document.number || "—"}</dd></div>
          <div><dt>{t[partyKind]}</dt><dd>{detail.document.partyName || "—"}</dd></div>
          <div><dt>{t.date}</dt><dd>{displayDate(detail.document.date, locale)}</dd></div>
          <div><dt>{t.total}</dt><dd>{formatMigratedValue(detail.document.total, locale, true)}</dd></div>
        </dl>
        <section className="report-document-lines" aria-labelledby="migrated-document-lines-title">
          <h3 id="migrated-document-lines-title">{t.lines}</h3>
          {detail.lines.length === 0 ? <p>{t.empty}</p> : <div className="report-document-lines-scroll">
            <table><thead><tr><th>{t.code}</th><th>{t.name}</th><th>{t.quantity}</th><th>{t.unitPrice}</th><th>{t.subtotal}</th></tr></thead>
              <tbody>{detail.lines.map((line) => <tr key={line.position}>
                <td>{line.code || "—"}</td><td>{line.name || "—"}</td>
                <td className="migrated-document-number">{formatMigratedValue(line.quantity, locale)}</td>
                <td className="migrated-document-number">{formatMigratedValue(line.unitPrice, locale, true)}</td>
                <td className="migrated-document-number">{formatMigratedValue(line.total, locale, true)}</td>
              </tr>)}</tbody>
            </table>
          </div>}
        </section>
      </>}
      </div>
      <footer className="erp-dialog-actions-row"><DialogDismissButton type="button" onClick={onClose}>{t.close}</DialogDismissButton></footer>
    </section>
  </div>;
}
