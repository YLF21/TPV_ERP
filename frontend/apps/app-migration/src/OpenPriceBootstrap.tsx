import { useState } from "react";
import { messages } from "./i18n";
import { canonicalTaxPercent } from "./plan";
import type { Locale, MigrationPlan, MigrationRow } from "./types";

type Props = { locale: Locale; row: MigrationRow | null; plan: MigrationPlan; disabled: boolean; onChange(plan: MigrationPlan): void };

export function OpenPriceBootstrap({ locale, row, plan, disabled, onChange }: Props) {
  const t = messages(locale);
  const [taxPercent, setTaxPercent] = useState("");
  const [error, setError] = useState(false);
  const sourceName = typeof row?.source.NombreES === "string" ? row.source.NombreES.trim() : undefined;
  const eligible = row && /^articulo:[1-9][0-9]*$/.test(row.sourceRowId) && String(row.source.ArticuloID) === "0"
    && typeof sourceName === "string" && Boolean(sourceName.trim()) && sourceName.length <= 240;
  const adopted = plan.openPriceBootstrap;
  function adopt() {
    const canonical = canonicalTaxPercent(taxPercent);
    if (!eligible || typeof sourceName !== "string" || canonical === null) { setError(true); return; }
    onChange({ ...plan, openPriceBootstrap: { rowId: row.sourceRowId, sourceCode: "0", sourceName, targetTaxPercent: canonical } });
    setError(false);
  }
  function revoke() {
    const { openPriceBootstrap: _previous, ...rest } = plan;
    onChange(rest);
    setError(false); setTaxPercent("");
  }
  return <section className="panel" aria-labelledby="open-price-title">
    <div className="section-heading"><div><h2 id="open-price-title">{t.openPriceTitle}</h2><p>{t.openPriceHelp}</p></div></div>
    {adopted ? <><p className="result-ok">{t.openPriceApplied}: <code>{adopted.rowId}</code> · {adopted.sourceName} · {adopted.targetTaxPercent}%</p>
      <button type="button" disabled={disabled} onClick={revoke}>{t.openPriceUndo}</button></> : !eligible ? <p role="note" className="exclusion-notice">{t.openPriceUnavailable}</p> : <>
      <dl className="verified-destination"><dt>{t.source}</dt><dd><code>{row.sourceRowId}</code> · {sourceName} · {t.targetCode}: 0</dd>
        <dt>{t.targetRetailPrice}</dt><dd>{String(row.source.PrecioDetalle ?? "—")}</dd></dl>
        <label htmlFor="open-price-tax">{t.openPriceTax}
          <input id="open-price-tax" type="text" inputMode="decimal" value={taxPercent} onChange={(event) => { setTaxPercent(event.target.value); setError(false); }} disabled={disabled} aria-invalid={error} aria-describedby="open-price-tax-help" />
        </label>
        <p id="open-price-tax-help" className="help-text">{t.openPriceTaxHelp}</p>
        {error && <p role="alert" className="error">{t.openPriceTaxInvalid}</p>}
        <button type="button" className="primary" disabled={disabled} onClick={adopt}>{t.openPriceAdopt}</button>
    </>}
  </section>;
}
