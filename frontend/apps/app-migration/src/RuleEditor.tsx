import { useEffect, useState } from "react";
import { messages } from "./i18n";
import { selectionFor, validateRule } from "./plan";
import type { Locale, MigrationRule, Rounding, SourceTable } from "./types";

type Props = { locale: Locale; table: SourceTable; selected: string[]; query: string; filters: Record<string, string>; filteredCount?: number; sourceRowId?: string;
  rules: MigrationRule[]; onAdd(rule: MigrationRule): void; onRemove(id: string): void; disabled: boolean };

export function RuleEditor({ locale, table, selected, query, filters, filteredCount, sourceRowId, rules, onAdd, onRemove, disabled }: Props) {
  const t = messages(locale);
  const [type, setType] = useState<Exclude<MigrationRule["type"], "COLUMN_MAPPING" | "ADDRESS_FIELD_OMISSION">>("FIELD_MAPPING");
  const [scope, setScope] = useState("all");
  const [mode, setMode] = useState<"KEEP" | "SWAP" | "COPY_BARCODE_TO_CODE">("SWAP");
  const [sourceField, setSourceField] = useState("");
  const [targetField, setTargetField] = useState("");
  const [expiryField, setExpiryField] = useState("");
  const [pointsPerUnit, setPointsPerUnit] = useState("");
  const [eurosPerUnit, setEurosPerUnit] = useState("");
  const [factor, setFactor] = useState("");
  const [quantityFields, setQuantityFields] = useState<string[]>([]);
  const [priceFields, setPriceFields] = useState<string[]>([]);
  const [error, setError] = useState("");
  const [mappingMode, setMappingMode] = useState("field");
  const [constantValue, setConstantValue] = useState("");
  const [rounding, setRounding] = useState<Rounding>("EXACT");
  const [decimalFields, setDecimalFields] = useState<string[]>([]);
  useEffect(() => {
    setSourceField(table.name === "punto" && table.columns.some((field) => field.name === "Saldo") ? "Saldo" : "");
    setTargetField(table.name === "punto" && table.columns.some((field) => field.name === "EmpresaID") ? "EmpresaID" : "");
    setExpiryField(""); setQuantityFields([]); setPriceFields([]);
    setType(table.name === "articulo" ? "PRODUCT_IDENTIFIER" : table.name === "punto" ? "POINTS_TO_LOYALTY" : "FIELD_MAPPING");
    setScope("all"); setError(""); setDecimalFields([]); setRounding("EXACT");
  }, [table.name]);
  const fields = table.columns.filter((column) => !column.masked);
  const destinationFields = table.name === "articulo"
    ? ["targetRetailPrice", "targetWholesalePrice", "targetMemberPrice", "targetCostPrice", "targetCategoryId", "targetTaxId", "targetUnit", "targetTaxesIncluded",
      "targetPriceUseMode", "targetOfferStartsOn", "targetOfferEndsOn", "targetOfferPrice"]
    : ["cliente", "proveedor"].includes(table.name) ? ["targetDocumentType", "targetDocumentNumber"]
    : table.name === "stock" ? ["targetWarehouseId"] : table.name === "articuloclase" ? ["targetTaxId"] : [];
  const hasConversions = destinationFields.length > 0 || table.name === "punto";
  const destinationLabel = (field: string) => field in t ? t[field as keyof typeof t] : field;
  const isOfferField = targetField === "targetPriceUseMode" || targetField.startsWith("targetOffer");
  const constantLabel = (field: string, value: string) => field === "targetPriceUseMode" && ["NORMAL", "OFFER_PRICE"].includes(value)
    ? t[value as "NORMAL" | "OFFER_PRICE"] : value;
  const quantityNames = table.name === "articulo" ? ["MiniStock", "MaxiStock", "CantidadPorUnidad"] : ["stock", "MiniStock"];
  const priceNames = table.name === "articulo" ? ["PrecioDetalle", "PrecioMayor", "PrecioSocio", "PrecioCoste", "PrecioOferta"] : [];
  const roundNames = ["cliente", "proveedor"].includes(table.name) ? ["Descuento"] : [...quantityNames, ...priceNames];
  const roundFields = fields.filter((field) => roundNames.includes(field.name));
  const scale = ["cliente", "proveedor"].includes(table.name) ? 2 : 3;
  const roundingSelect = <label htmlFor="rounding-mode">{t.rounding}<select id="rounding-mode" value={rounding} onChange={(event) => setRounding(event.target.value as Rounding)}>
    {(["EXACT", "HALF_UP", "DOWN"] as const).map((mode) => <option key={mode} value={mode}>{t[mode]}</option>)}</select></label>;
  const fieldSelect = (id: string, label: string, value: string, setValue: (value: string) => void) => <label htmlFor={id}>{label}
    <select id={id} value={value} onChange={(event) => setValue(event.target.value)}>
      <option value="">{t.choose}</option>{fields.map((field) => <option key={field.name}>{field.name}</option>)}
    </select></label>;
  function add() {
    setError("");
    let selection;
    try { selection = scope==="filtered" && sourceRowId ? {rowIds:[sourceRowId]} : selectionFor(scope, selected, query, filters); }
    catch { setError(t.selectFirst); return; }
    const base = { id: crypto.randomUUID(), table: table.name, ...(selection ? { selection } : {}) };
    let rule: MigrationRule;
    switch (type) {
      case "PRODUCT_IDENTIFIER": rule = { ...base, type, mode }; break;
      case "POINTS_TO_LOYALTY": rule = { ...base, type, pointsField: sourceField, customerField: targetField,
        ...(expiryField ? { expiryField } : {}), pointsPerUnit, eurosPerUnit, destination: "LOYALTY", rounding }; break;
      case "FIELD_MAPPING": rule = { ...base, type, ...(mappingMode === "constant" ? { constantValue } : { sourceField }), targetField }; break;
      case "UNIT_FACTOR": rule = { ...base, type, quantityFields, priceFields, factor, rounding }; break;
      case "DECIMAL_ROUNDING": rule = { ...base, type, fields: decimalFields, scale, rounding }; break;
    }
    if (!validateRule(rule)) {
      setError(rule.type === "FIELD_MAPPING" && rule.targetField === "targetOfferPrice" ? t.offerPriceMinimum : t.ruleInvalid);
      return;
    }
    onAdd(rule);
  }
  return <section className="panel conversion-panel" aria-labelledby="rules-title">
    <div className="section-heading"><div><h2 id="rules-title">{t.rules}</h2><p>{t.ruleHelp}</p></div></div>
    {hasConversions ? <fieldset disabled={disabled || table.status === "EXCLUDED"} className="rule-form">
      <legend>{t.addRule} · {table.name}</legend>
      <div className="form-grid"><label htmlFor="rule-type">{t.ruleType}<select id="rule-type" value={type} onChange={(event) => setType(event.target.value as typeof type)}>
        {table.name === "articulo" && <option value="PRODUCT_IDENTIFIER">{t.PRODUCT_IDENTIFIER}</option>}
        {table.name === "punto" && <option value="POINTS_TO_LOYALTY">{t.POINTS_TO_LOYALTY}</option>}
        {destinationFields.length > 0 && <option value="FIELD_MAPPING">{t.FIELD_MAPPING}</option>}
        {["articulo", "stock"].includes(table.name) && <option value="UNIT_FACTOR">{t.UNIT_FACTOR}</option>}
        {["articulo", "stock", "cliente", "proveedor"].includes(table.name) && <option value="DECIMAL_ROUNDING">{t.DECIMAL_ROUNDING}</option>}
      </select></label>
      <label htmlFor="rule-scope">{t.scope}<select id="rule-scope" value={scope} onChange={(event) => setScope(event.target.value)}>
        <option value="all">{t.allRows}</option><option value="filtered" disabled={!query.trim() && !Object.keys(filters).length && !sourceRowId}>{t.filteredRows}</option>
        <option value="selected">{t.selectedRows} ({selected.length})</option>
      </select></label></div>
      {type === "PRODUCT_IDENTIFIER" && <label htmlFor="identifier-mode">{t.mode}<select id="identifier-mode" value={mode} onChange={(event) => setMode(event.target.value as typeof mode)}>
        <option value="KEEP">{t.KEEP}</option><option value="SWAP">{t.SWAP}</option><option value="COPY_BARCODE_TO_CODE">{t.COPY_BARCODE_TO_CODE}</option>
      </select></label>}
      {type === "FIELD_MAPPING" && <><div className="form-grid">
        <label htmlFor="mapping-mode">{t.mappingMode}<select id="mapping-mode" value={mappingMode} onChange={(event) => setMappingMode(event.target.value)}>
          <option value="field">{t.copyField}</option><option value="constant">{t.constantValue}</option></select></label>
        <label htmlFor="target-field">{t.targetField}<select id="target-field" value={targetField} onChange={(event) => { setTargetField(event.target.value); setConstantValue(""); }}>
          <option value="">{t.choose}</option>{destinationFields.map((field) => <option key={field} value={field}>{destinationLabel(field)}</option>)}</select></label>
        {mappingMode === "field" ? fieldSelect("source-field", t.sourceField, sourceField, setSourceField) : <label htmlFor="mapping-value">{t.constantValue}
          {targetField === "targetDocumentType" ? <select id="mapping-value" value={constantValue} onChange={(event) => setConstantValue(event.target.value)}>
            <option value="">{t.choose}</option>{[...(table.name === "cliente" ? ["DNI"] : []), "NIF", "CIF", "NIE", "PASAPORTE", "OTRO"].map((value) => <option key={value}>{value}</option>)}</select>
            : targetField === "targetTaxesIncluded" ? <select id="mapping-value" value={constantValue} onChange={(event) => setConstantValue(event.target.value)}>
              <option value="">{t.choose}</option><option value="true">{t.taxesIncluded}</option><option value="false">{t.taxesExcluded}</option></select>
            : targetField === "targetUnit" ? <select id="mapping-value" value={constantValue} onChange={(event) => setConstantValue(event.target.value)}>
              <option value="">{t.choose}</option>{(["UNIT", "WEIGHT", "SERVICE"] as const).map((unit) => <option key={unit} value={unit}>{t[unit]}</option>)}</select>
            : targetField === "targetPriceUseMode" ? <select id="mapping-value" value={constantValue} onChange={(event) => setConstantValue(event.target.value)}>
              <option value="">{t.choose}</option>{(["NORMAL", "OFFER_PRICE"] as const).map((mode) => <option key={mode} value={mode}>{t[mode]}</option>)}</select>
            : ["targetOfferStartsOn", "targetOfferEndsOn"].includes(targetField) ? <input id="mapping-value" type="date" value={constantValue} onChange={(event) => setConstantValue(event.target.value)} />
            : targetField === "targetOfferPrice" ? <input id="mapping-value" type="number" min="0.01" step="0.001" inputMode="decimal" value={constantValue} onChange={(event) => setConstantValue(event.target.value)} />
            : <input id="mapping-value" value={constantValue} maxLength={255} onChange={(event) => setConstantValue(event.target.value)} />}</label>}
      </div><p className="help-text">{targetField === "targetTaxesIncluded" ? t.taxChoiceHelp : isOfferField ? t.offerChoiceHelp : t.mappingHelp}
        {targetField === "targetOfferPrice" && ` ${t.offerPriceMinimum}`}</p></>}
      {type === "POINTS_TO_LOYALTY" && <><div className="form-grid">
        {fieldSelect("points-field", t.pointsField, sourceField, setSourceField)}{fieldSelect("customer-field", t.customerField, targetField, setTargetField)}
        <label htmlFor="points-rate">{t.pointsPerUnit}<input id="points-rate" inputMode="decimal" value={pointsPerUnit} onChange={(event) => setPointsPerUnit(event.target.value)} /></label>
        <label htmlFor="euros-rate">{t.eurosPerUnit}<input id="euros-rate" inputMode="decimal" value={eurosPerUnit} onChange={(event) => setEurosPerUnit(event.target.value)} /></label>
        <label htmlFor="expiry-field">{t.expiryField}<select id="expiry-field" value={expiryField} onChange={(event) => setExpiryField(event.target.value)}>
          <option value="">{t.none}</option>{fields.filter((field) => /caduc|expir/i.test(field.name)).map((field) => <option key={field.name}>{field.name}</option>)}</select></label>
        {roundingSelect}
      </div><p className="help-text">{t.ratioHelp} {t.noExpiry}</p></>}
      {type === "UNIT_FACTOR" && <><div className="form-grid">
        <label htmlFor="quantity-fields">{t.quantityFields}<select multiple id="quantity-fields" value={quantityFields} onChange={(event) => setQuantityFields(Array.from(event.target.selectedOptions, (option) => option.value))}>
          {fields.filter((field) => quantityNames.includes(field.name)).map((field) => <option key={field.name}>{field.name}</option>)}
        </select></label><label htmlFor="price-fields">{t.priceFields}<select multiple id="price-fields" value={priceFields} onChange={(event) => setPriceFields(Array.from(event.target.selectedOptions, (option) => option.value))}>
          {fields.filter((field) => priceNames.includes(field.name)).map((field) => <option key={field.name}>{field.name}</option>)}
        </select></label><label htmlFor="unit-factor">{t.factor}<input id="unit-factor" inputMode="decimal" value={factor} onChange={(event) => setFactor(event.target.value)} /></label>
        {roundingSelect}
      </div><p className="help-text">{t.unitHelp}</p></>}
      {type === "DECIMAL_ROUNDING" && <><div className="form-grid"><label htmlFor="decimal-fields">{t.decimalFields}<select multiple id="decimal-fields" value={decimalFields}
        onChange={(event) => setDecimalFields(Array.from(event.target.selectedOptions, (option) => option.value))}>{roundFields.map((field) => <option key={field.name}>{field.name}</option>)}</select></label>
        {roundingSelect}</div><p className="help-text">{t.decimalScale}: {scale}. {t.roundingHelp}</p></>}
      <p className="help-text">{t.scope}: {scope==="all" ? t.allRows : scope==="filtered" ? t.filteredRows : t.selectedRows} · {(scope==="all" ? table.rowCount : scope==="selected" ? selected.length : filteredCount)?.toLocaleString(locale) ?? "—"} {t.rows}</p>
      {error && <p role="alert" className="error">{error}</p>}
      <button type="button" className="primary" onClick={add}>{t.addRule}</button>
    </fieldset> : <p className="empty-small">{t.noConversions}</p>}
    <div className="table-scroll"><table className="data-table"><thead><tr><th>#</th><th>{t.table}</th><th>{t.ruleType}</th><th>{t.scope}</th><th>{t.detail}</th><th>{t.remove}</th></tr></thead>
      <tbody>{rules.map((rule, index) => <tr key={rule.id}><td>{index + 1}</td><td>{rule.table}</td><td>{t[rule.type]}</td>
        <td>{rule.selection?.rowIds ? `${rule.selection.rowIds.length} ${t.selected}` : rule.selection ? t.filteredRows : t.allRows}</td>
        <td>{rule.type === "ADDRESS_FIELD_OMISSION" ? `${rule.selection.rowIds[0]} · ${destinationLabel(rule.targetField)} → ${t.leaveEmpty}` : rule.type === "COLUMN_MAPPING" ? `${rule.sourceField} → ${destinationLabel(rule.targetField)}` : rule.type === "PRODUCT_IDENTIFIER" ? t[rule.mode] : rule.type === "POINTS_TO_LOYALTY" ? `${rule.pointsPerUnit} → ${rule.eurosPerUnit} EUR`
          : rule.type === "FIELD_MAPPING" ? `${rule.constantValue !== undefined ? constantLabel(rule.targetField, rule.constantValue) : rule.sourceField} → ${destinationLabel(rule.targetField)}`
          : rule.type === "DECIMAL_ROUNDING" ? `${rule.fields.join(", ")} · ${rule.scale} · ${t[rule.rounding]}` : `× ${rule.factor}`}</td>
        <td><button type="button" disabled={disabled} onClick={() => onRemove(rule.id)} aria-label={`${t.remove} ${index + 1}`}>{t.remove}</button></td></tr>)}</tbody>
    </table>{rules.length === 0 && <p className="empty-small">{t.noRules}</p>}</div>
  </section>;
}
