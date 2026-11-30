import { useState, type FocusEvent } from "react";
import { messages } from "./i18n";
import { displayValue } from "./plan";
import type { Locale, MigrationResolution, PartyConflict, ProductConflict } from "./types";

export type Section = "clients" | "suppliers" | "products" | "vouchers";
type Props = { locale: Locale; value: MigrationResolution; onChange(value: MigrationResolution): void; disabled: boolean;
  section: Section; onSectionChange(section: Section): void;
  onViewVouchers?: () => void;
  onLocate?: (table: "cliente" | "proveedor" | "articulo" | "vale", sourceId: string) => void };
const filled = (value: string | null) => Boolean(value?.trim());
export const partyComplete = (item: PartyConflict) => filled(item.resolvedDocumentType) && filled(item.resolvedDocumentNumber);
export function ConflictEditor({ locale, value, onChange, disabled, section, onSectionChange, onLocate, onViewVouchers }: Props) {
  const t = messages(locale);
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState("");
  const [pendingOnly, setPendingOnly] = useState(false);
  const [editingToken, setEditingToken] = useState<string | null>(null);
  const parties = value.parties.filter((party) => party.kind === (section === "clients" ? "CUSTOMER" : "SUPPLIER"));
  const items = section === "products" ? value.productIdentifiers : section === "vouchers" ? [] : parties;
  const readOnly = section === "products" || section === "vouchers";
  const complete = (item: PartyConflict | ProductConflict) => readOnly || partyComplete(item as PartyConflict);
  const matching = (item: PartyConflict | ProductConflict) => {
    const term = search.trim().toLocaleLowerCase();
    if (!term) return true;
    const values = section === "products" ? [(item as ProductConflict).identifier,
      ...(item as ProductConflict).candidates.flatMap((candidate) => [candidate.sourceId, candidate.displayName])]
      : [(item as PartyConflict).sourceId, (item as PartyConflict).displayName, (item as PartyConflict).currentDocumentNumber];
    return values.some((entry) => String(entry ?? "").toLocaleLowerCase().includes(term));
  };
  const visible = items.filter((item) => (readOnly || !pendingOnly || !complete(item) || item.token === editingToken) && matching(item));
  const pending = readOnly ? 0 : items.filter((item) => !complete(item)).length;
  const total = value.parties.length;
  const totalPending = value.parties.filter((item) => !partyComplete(item)).length;
  const pageSize = 40;
  const effectivePage = Math.min(page, Math.max(0, Math.ceil(visible.length / pageSize) - 1));
  const pageItems = visible.slice(effectivePage * pageSize, (effectivePage + 1) * pageSize);
  const editingHandlers = (token: string) => ({
    onFocusCapture: () => setEditingToken(token),
    onBlurCapture: (event: FocusEvent<HTMLElement>) => {
      if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setEditingToken(null);
    },
  });
  const locate = (table: "cliente" | "proveedor" | "articulo" | "vale", sourceId: string) => onLocate?.(table, sourceId);
  return <section className="panel" aria-labelledby="conflicts-title">
    <div className="section-heading"><div><h2 id="conflicts-title">{t.conflicts}</h2><p>{t.conflictHelp}</p>
      <p className="conflict-progress" role="status">{total - totalPending} / {total} {t.complete} · {totalPending} {t.pending}</p></div></div>
    <div className="tab-strip" role="tablist" aria-label={t.conflicts}>{(["clients", "suppliers", "products", "vouchers"] as const).map((key) => {
      const category = key === "clients" ? value.parties.filter((item) => item.kind === "CUSTOMER")
        : key === "suppliers" ? value.parties.filter((item) => item.kind === "SUPPLIER")
          : key === "products" ? value.productIdentifiers : [];
      const inventory = key === "products" || key === "vouchers";
      const categoryPending = inventory ? 0 : (category as PartyConflict[]).filter((item) => !partyComplete(item)).length;
      return <button key={key} type="button" role="tab" aria-selected={section === key} onClick={() => { onSectionChange(key); setPage(0); setSearch(""); setEditingToken(null); }}>
        {t[key]} {key !== "vouchers" && <span className="count-badge">{inventory ? category.length : `${categoryPending}/${category.length}`}</span>}</button>;
    })}</div>
    {section !== "vouchers" && <div className="conflict-toolbar"><label>{t.searchIssues}<input value={search} onChange={(event) => { setSearch(event.target.value); setPage(0); }} /></label>
      {!readOnly && <label className="conflict-pending-filter"><input type="checkbox" checked={pendingOnly} onChange={(event) => { setPendingOnly(event.target.checked); setPage(0); }} />{t.pendingOnly}</label>}
      <span>{readOnly ? `${items.length} ${t.informationalGroups}` : `${items.length - pending} / ${items.length} ${t.complete} · ${pending} ${t.pending}`}</span></div>}
    {section === "products" && <p className="voucher-status-note">{t.productConflictNote}</p>}
    {section === "vouchers" && <div className="voucher-status-note"><p>{t.voucherStatusNote}</p>
      {onViewVouchers && <button type="button" onClick={onViewVouchers}>{t.viewVoucherTable}</button>}</div>}
    <fieldset disabled={disabled} className="conflict-fields"><legend className="sr-only">{t[section]}</legend>
      {(section === "clients" || section === "suppliers") && <div className="table-scroll"><table className="data-table"><thead><tr>
        <th>{t.status}</th><th>{t.source}</th><th>{t.current}</th><th>{t.documentType}</th><th>{t.documentNumber}</th></tr></thead><tbody>
        {(pageItems as PartyConflict[]).map((party) => <tr key={party.token} {...editingHandlers(party.token)}><td>{partyComplete(party) ? t.complete : t.pending}</td>
          <td>{party.displayName}<small>{party.sourceId}</small>{onLocate && <button type="button" className="source-link" aria-label={`${t.locateSource} ${party.sourceId}`} onClick={() => locate(section === "clients" ? "cliente" : "proveedor", party.sourceId)}>{t.locateSource}</button>}</td>
          <td>{displayValue(party.currentDocumentNumber)}</td><td><select aria-label={`${t.documentType} ${party.sourceId}`} value={party.resolvedDocumentType ?? ""}
            onChange={(event) => onChange({ ...value, parties: value.parties.map((item) => item.token === party.token ? { ...item, resolvedDocumentType: event.target.value || null } : item) })}>
            <option value="">{t.choose}</option>{[...(party.kind === "CUSTOMER" ? ["DNI"] : []), "NIF", "CIF", "NIE", "PASAPORTE", "OTRO"].map((type) => <option key={type}>{type}</option>)}</select></td>
          <td><input aria-label={`${t.documentNumber} ${party.sourceId}`} maxLength={64} value={party.resolvedDocumentNumber ?? ""}
            onChange={(event) => onChange({ ...value, parties: value.parties.map((item) => item.token === party.token ? { ...item, resolvedDocumentNumber: event.target.value || null } : item) })} /></td></tr>)}
      </tbody></table></div>}
      {section === "products" && <div className="table-scroll"><table className="data-table"><thead><tr><th>{t.status}</th><th>{t.sharedBarcodeValue}</th><th>{t.candidates}</th></tr></thead><tbody>
        {(pageItems as ProductConflict[]).map((item) => <tr key={item.token}><td>{t.informational}</td><td>{item.identifier}</td><td>{item.candidates.map((candidate) => <div key={candidate.sourceId} className="conflict-candidate">{t.productCodeInBackup}: {candidate.sourceId} · {candidate.displayName}
            {onLocate && <button type="button" className="source-link" aria-label={`${t.locateSource} ${candidate.sourceId}`} onClick={() => locate("articulo", candidate.sourceId)}>{t.locateSource}</button>}</div>)}</td></tr>)}
      </tbody></table></div>}
      {items.length === 0 && section !== "vouchers" && <p className="empty-small">{t.noConflicts}</p>}
      {items.length > 0 && visible.length === 0 && <p className="empty-small">{t.noIssuesMatch}</p>}
    </fieldset>
    {section !== "vouchers" && <div className="pagination"><span>{visible.length} {t.rows}</span><button type="button" disabled={effectivePage === 0} onClick={() => setPage(effectivePage - 1)}>{t.previous}</button>
      <span>{t.page} {effectivePage + 1} / {Math.max(1, Math.ceil(visible.length / pageSize))}</span><button type="button" disabled={(effectivePage + 1) * pageSize >= visible.length} onClick={() => setPage(effectivePage + 1)}>{t.next}</button></div>}
  </section>;
}
