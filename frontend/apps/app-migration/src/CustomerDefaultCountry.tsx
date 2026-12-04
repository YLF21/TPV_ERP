import { messages } from "./i18n";
import type { Locale, MigrationPlan } from "./types";
import isoCountryCodes from "../../../shared/iso-country-codes.json";
import "./CustomerDefaultCountry.css";

const COUNTRY_CODES = isoCountryCodes.split(" ");

type Props = { locale: Locale; plan: MigrationPlan; disabled: boolean; onChange(country: string): void };

export function CustomerDefaultCountry({ locale, plan, disabled, onChange }: Props) {
  const t = messages(locale);
  const names = new Intl.DisplayNames([locale], { type: "region" });
  const options = COUNTRY_CODES.map(code => ({ code, name: names.of(code) ?? code }))
    .sort((a, b) => a.name.localeCompare(b.name, locale));
  return <section className="panel customer-country-panel" aria-labelledby="customer-country-title">
    <div className="section-heading"><div><h2 id="customer-country-title">{t.customerDefaultCountryTitle}</h2>
      <p>{t.customerDefaultCountryHelp}</p></div></div>
    <div className="customer-country-control"><label htmlFor="customer-default-country">{t.customerDefaultCountryLabel}
      <select id="customer-default-country" disabled={disabled} value={plan.conversions?.customerDefaultCountry ?? ""}
        onChange={event => onChange(event.target.value)}>
        <option value="">{t.customerDefaultCountryNone}</option>
        {options.map(({ code, name }) => <option key={code} value={code}>{name} ({code})</option>)}
      </select></label></div>
  </section>;
}
