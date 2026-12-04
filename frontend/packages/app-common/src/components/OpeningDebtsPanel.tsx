import { ApiError, apiProblemCode } from "../api/client";
import { findSaleOperationAuthorization, loadSalesOperationSecurity, saleOperationAuthorizationComplete,
  saleOperationCredentials, type SaleOperationAuthorization } from "../sale/operationSecurity";
import type { LocaleCode, TerminalContext, UserSession } from "../types";
import type { PaymentMethodView } from "../sale/paymentMethods";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { CashDenominationDialog, type CashDenominationCount } from "./CashDenominationDialog";
import { SaleOperationAuthorizationFields } from "./SaleOperationAuthorizationFields";
import { loadCashSessionReadiness, type CashSalesSessionReadiness } from "../sale/cashSessions";
import { loadOpeningDebtPaymentMethods, loadOpeningDebts, payOpeningDebt,
  type OpeningDebt, type OpeningDebtParty } from "./openingDebtsApi";
import "./OpeningDebtsPanel.css";

type Props = { party: OpeningDebtParty; partyId: string; partyName: string; onPayment?: () => void; onBusyChange?: (busy: boolean) => void; locale: LocaleCode; session: UserSession; terminalContext?: TerminalContext; t: (key: string) => string };
const PAGE_SIZE = 50;

export function canReadOpeningDebts(session: UserSession, party: OpeningDebtParty = "customers") {
  return session.permissions.includes("ADMIN") || party === "customers" && session.permissions.includes("CUSTOMER_RECEIVABLES_READ");
}
export function canPayOpeningDebts(session: UserSession, party: OpeningDebtParty = "customers") {
  return session.permissions.includes("ADMIN") || party === "customers" && session.permissions.includes("CUSTOMER_RECEIVABLES_PAY");
}

function cents(value: string, allowTrailingZeros = false): bigint | null {
  if (!/^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(value)) return null;
  const [whole, fraction = ""] = value.split(".");
  if (fraction.length > 2 && (!allowTrailingZeros || !/^0*$/.test(fraction.slice(2)))) return null;
  return BigInt(whole) * 100n + BigInt((fraction + "00").slice(0, 2));
}

export function OpeningDebtsPanel(props: Props) {
  if (!props.partyId || !canReadOpeningDebts(props.session, props.party)) return null;
  // Remount the complete payment state when identity or authorization changes.
  return <PartyOpeningDebtsPanel key={`${props.party}:${props.partyId}:${props.session.accessToken}:${props.session.permissions.join(",")}`} {...props} />;
}

function PartyOpeningDebtsPanel({ party, partyId, partyName, locale, session, terminalContext, t, onPayment, onBusyChange }: Props) {
  const canPay = canPayOpeningDebts(session, party);
  const [offset, setOffset] = useState(0);
  const [reload, setReload] = useState(0);
  const [debts, setDebts] = useState<OpeningDebt[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(false);
  const [methods, setMethods] = useState<PaymentMethodView[]>([]);
  const [methodsError, setMethodsError] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [methodId, setMethodId] = useState("");
  const [amount, setAmount] = useState("");
  const [reference, setReference] = useState("");
  const [transferDate, setTransferDate] = useState("");
  const [denominations, setDenominations] = useState<CashDenominationCount[]>([]);
  const [counting, setCounting] = useState(false);
  const [authorizerUsername, setAuthorizerUsername] = useState("");
  const [authorizerPassword, setAuthorizerPassword] = useState("");
  const [cashReadiness, setCashReadiness] = useState<CashSalesSessionReadiness | null>(null);
  const [cashAuthorization, setCashAuthorization] = useState<SaleOperationAuthorization | null>(null);
  const [cashPolicyError, setCashPolicyError] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [paying, setPaying] = useState(false);
  const [paymentMessage, setPaymentMessage] = useState("");
  const [paymentError, setPaymentError] = useState(false);
  const mounted = useRef(true);
  const paymentLock = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; onBusyChange?.(false); };
  }, [onBusyChange]);
  const belongsToParty = (debt: OpeningDebt) => debt.partyId === partyId && debt.supplier === (party === "suppliers");
  const listGeneration = useRef(0);
  const methodGeneration = useRef(0);
  const attempt = useRef<{ signature: string; requestId: string } | null>(null);
  const selected = debts.find((debt) => debt.id === selectedId) ?? null;
  const method = methods.find((entry) => entry.id === methodId);
  const transfer = method?.name.trim().toUpperCase() === "TRANSFERENCIA";
  const supplierCash = party === "suppliers" && method?.name.trim().toUpperCase() === "EFECTIVO";
  const normalizedAmount = amount.replace(",", ".");
  const amountCents = cents(normalizedAmount);
  const outstandingCents = selected ? cents(selected.outstanding, true) : null;
  const amountValid = amountCents !== null && amountCents > 0n && outstandingCents !== null && amountCents <= outstandingCents;
  const evidenceValid = !transfer || Boolean(reference.trim() && transferDate);
  const referenceValid = !method?.requiresReference || Boolean(reference.trim());
  const countCents = denominations.reduce((total, row) => total + BigInt(Math.round(row.denomination * 100)) * BigInt(row.quantity), 0n);
  const cashValid = !supplierCash || Boolean(cashReadiness?.open && cashAuthorization
    && saleOperationAuthorizationComplete(cashAuthorization, authorizerUsername, authorizerPassword)
    && (!cashReadiness.requireWithdrawalBreakdown || denominations.length > 0)
    && (denominations.length === 0 || countCents === amountCents));
  const formValid = Boolean(canPay && !loading && !loadError && selected && belongsToParty(selected) && method && amountValid && evidenceValid && referenceValid && cashValid);
  const localeTag = locale === "zh" ? "zh-CN" : locale === "en" ? "en-GB" : "es-ES";
  const dateFormatter = new Intl.DateTimeFormat(localeTag, { year: "numeric", month: "2-digit", day: "2-digit" });

  useEffect(() => {
    const generation = ++listGeneration.current;
    setLoading(true); setLoadError(false);
    void loadOpeningDebts(party, partyId, offset, session.accessToken)
      .then((rows) => {
        if (listGeneration.current !== generation) return;
        if (rows.some((row) => !belongsToParty(row))) throw new Error("DEBT_PARTY_MISMATCH");
        setDebts(rows);
        setSelectedId((current) => rows.some((row) => row.id === current) ? current : rows[0]?.id ?? null);
      })
      .catch(() => { if (listGeneration.current === generation) { setDebts([]); setSelectedId(null); setLoadError(true); } })
      .finally(() => { if (listGeneration.current === generation) setLoading(false); });
    return () => { if (listGeneration.current === generation) listGeneration.current++; };
  }, [party, partyId, offset, reload, session.accessToken]);

  useEffect(() => {
    const generation = ++methodGeneration.current;
    setMethods([]); setMethodId(""); setMethodsError(false);
    if (!canPay) return;
    void loadOpeningDebtPaymentMethods(party, session.accessToken)
      .then((loaded) => {
        if (methodGeneration.current !== generation) return;
        setMethods(loaded.filter((entry) => entry.active && ["EFECTIVO", "TRANSFERENCIA"].includes(entry.name.trim().toUpperCase())));
      })
      .catch(() => { if (methodGeneration.current === generation) setMethodsError(true); });
    return () => { if (methodGeneration.current === generation) methodGeneration.current++; };
  }, [party, canPay, reload, session.accessToken]);

  useEffect(() => {
    setCashReadiness(null); setCashAuthorization(null); setCashPolicyError(false);
    if (!supplierCash) return;
    const terminalId = terminalContext?.terminalId;
    const token = session.accessToken;
    if (!terminalId || !token) { setCashPolicyError(true); return; }
    let active = true;
    void Promise.all([
      loadCashSessionReadiness(terminalId, token),
      loadSalesOperationSecurity(token),
    ]).then(([readiness, configuration]) => {
      if (!active) return;
      const authorization = findSaleOperationAuthorization(configuration, "CASH_MOVEMENT", session.permissions);
      if (!authorization) { setCashPolicyError(true); return; }
      setCashReadiness(readiness); setCashAuthorization(authorization);
    }).catch(() => { if (active) setCashPolicyError(true); });
    return () => { active = false; };
  }, [supplierCash, terminalContext?.terminalId, session.accessToken, session.permissions]);

  function chooseDebt(id: string) {
    if (id === selectedId) return;
    setSelectedId(id); setAmount(""); setReference(""); setTransferDate("");
    setDenominations([]); setAuthorizerUsername(""); setAuthorizerPassword("");
    setConfirming(false); setPaymentMessage(""); setPaymentError(false); attempt.current = null;
  }
  function formatDate(date: string) {
    const parsed = new Date(`${date}T00:00:00`);
    return Number.isNaN(parsed.getTime()) ? date : dateFormatter.format(parsed);
  }
  function formatAmount(value: string) {
    const [integer, fraction] = value.split(".");
    const grouped = integer.replace(/\B(?=(\d{3})+(?!\d))/g, locale === "es" ? "." : ",");
    return `${grouped}${fraction === undefined ? "" : `${locale === "es" ? "," : "."}${fraction}`} €`;
  }
  function changeField(setter: (value: string) => void, value: string) { setter(value); setConfirming(false); setPaymentMessage(""); setPaymentError(false); }

  async function submitPayment(event: FormEvent) {
    event.preventDefault();
    if (!selected || !method || !formValid || paymentLock.current) return;
    if (!confirming) { setConfirming(true); return; }
    const payment = {
      methodId: method.id, amount: normalizedAmount, reference: reference.trim() || null,
      transferDate: transfer ? transferDate : null,
      ...(supplierCash && cashAuthorization ? {
        denominations,
        ...saleOperationCredentials(cashAuthorization, authorizerUsername, authorizerPassword),
      } : {}),
    };
    // Match the payment fields used by the server to recognize a replay.
    // Reformatting the amount or re-entering cash evidence must not create another payment.
    const signature = JSON.stringify({ party, partyId, debtId: selected.id, methodId: payment.methodId,
      amountCents: String(amountCents), reference: payment.reference, transferDate: payment.transferDate });
    if (attempt.current?.signature !== signature) attempt.current = { signature, requestId: globalThis.crypto.randomUUID() };
    paymentLock.current = true; onBusyChange?.(true);
    setPaying(true); setPaymentMessage(""); setPaymentError(false);
    try {
      const result = await payOpeningDebt(party, partyId, selected.id, { requestId: attempt.current.requestId, ...payment }, session.accessToken);
      if (!mounted.current) return;
      if (!belongsToParty(result.debt) || result.debt.id !== selected.id) throw new Error("DEBT_PARTY_MISMATCH");
      setDebts((current) => current.map((row) => row.id === result.debt.id ? result.debt : row));
      setAmount(""); setReference(""); setTransferDate(""); setDenominations([]);
      setAuthorizerUsername(""); setAuthorizerPassword(""); setConfirming(false);
      setPaymentMessage(t(party === "customers" ? "openingDebts.collectionSuccess" : "openingDebts.paymentSuccess")); attempt.current = null;
      onPayment?.();
    } catch (error) {
      if (!mounted.current) return;
      setPaymentError(true);
      const code = apiProblemCode(error);
      const known = new Set(["DEBT_CASH_SESSION_REQUIRED", "DEBT_PAYMENT_EXCEEDS_OUTSTANDING", "DEBT_TRANSFER_EVIDENCE_REQUIRED",
        "DEBT_PAYMENT_REFERENCE_REQUIRED", "DEBT_PAYMENT_METHOD_INVALID", "DEBT_PAYMENT_METHOD_UNSUPPORTED", "DEBT_PAYMENT_REQUEST_CONFLICT"]);
      setPaymentMessage(known.has(code ?? "") ? t(`openingDebts.${code}`)
        : supplierCash && error instanceof ApiError && typeof error.problem?.detail === "string" && error.problem.detail
          ? error.problem.detail : t("openingDebts.debtPaymentError"));
    } finally { paymentLock.current = false; if (mounted.current) { setPaying(false); onBusyChange?.(false); } }
  }

  return <section className="opening-debt-panel" aria-label={t("openingDebts.openingDebts")}>
    <header className="opening-debt-header"><div><h3>{t("openingDebts.openingDebts")}</h3><p>{partyName} · {t("openingDebts.openingDebtsHelp")}</p></div>
      <button type="button" onClick={() => setReload((value) => value + 1)} disabled={loading || paying}>{t("common.refresh")}</button></header>
    <div className="opening-debt-layout"><div className="opening-debt-list"><table><thead><tr>
      <th>{t("openingDebts.date")}</th><th>{t("openingDebts.document")}</th><th>{t("openingDebts.debtStatus")}</th><th>{t("openingDebts.outstanding")}</th>
    </tr></thead><tbody>{debts.map((debt) => <tr key={debt.id} className={selectedId === debt.id ? "selected" : ""}>
      <td>{formatDate(debt.date)}</td><td><button type="button" disabled={paying} onClick={() => chooseDebt(debt.id)} aria-current={selectedId === debt.id ? "true" : undefined}>{debt.sourceReference || "—"}</button></td><td>{t(`openingDebts.debtStatus.${debt.status}`)}</td><td>{formatAmount(debt.outstanding)}</td>
    </tr>)}</tbody></table>
      {loading && <p className="opening-debt-state">{t("common.loading")}</p>}
      {!loading && loadError && <p className="opening-debt-state" role="alert">{t("openingDebts.debtLoadError")}</p>}
      {!loading && !loadError && debts.length === 0 && <p className="opening-debt-state">{t("openingDebts.debtEmpty")}</p>}
      <footer><button type="button" disabled={paying || loading || offset === 0} onClick={() => { chooseDebt(""); setOffset(Math.max(0, offset - PAGE_SIZE)); }}>{t("openingDebts.previous")}</button>
        <span>{debts.length ? offset + 1 : 0}–{offset + debts.length}</span>
        <button type="button" disabled={paying || loading || debts.length < PAGE_SIZE} onClick={() => { chooseDebt(""); setOffset(offset + PAGE_SIZE); }}>{t("openingDebts.next")}</button></footer></div>
      <aside className="opening-debt-detail">{selected ? <><h4>{partyName}</h4>
        <dl><div><dt>{t("openingDebts.document")}</dt><dd>{selected.sourceReference || "—"}</dd></div>
          <div><dt>{t("openingDebts.openingAmount")}</dt><dd>{formatAmount(selected.opening)}</dd></div>
          <div><dt>{t("openingDebts.paidAmount")}</dt><dd>{formatAmount(selected.paid)}</dd></div>
          <div><dt>{t("openingDebts.outstanding")}</dt><dd>{formatAmount(selected.outstanding)}</dd></div></dl>
        {canPay && ["PENDIENTE", "PARCIAL"].includes(selected.status) && <form onSubmit={(event) => void submitPayment(event)}>
          <fieldset disabled={paying}><h4>{t(party === "customers" ? "openingDebts.registerCollection" : "openingDebts.registerPayment")}</h4>
          {methodsError && <p role="alert">{t("openingDebts.debtMethodsError")}</p>}
          <label>{t("openingDebts.debtMethod")}<select value={methodId} onChange={(event) => { changeField(setMethodId, event.target.value); setDenominations([]); setAuthorizerUsername(""); setAuthorizerPassword(""); }} required>
            <option value="">{t("openingDebts.chooseMethod")}</option>{methods.map((entry) => <option key={entry.id} value={entry.id}>{entry.name}</option>)}</select></label>
          <label>{t("openingDebts.debtAmount")}<input type="text" inputMode="decimal" maxLength={23} value={amount} onChange={(event) => { changeField(setAmount, event.target.value); setDenominations([]); }} required /></label>
          {amount && !amountValid && <p className="opening-debt-validation" role="alert">{t("openingDebts.debtAmountInvalid")}</p>}
          <label>{t("openingDebts.debtReference")}<input type="text" maxLength={128} value={reference} onChange={(event) => changeField(setReference, event.target.value)} required={transfer || method?.requiresReference} /></label>
          {transfer && <label>{t("openingDebts.transferDate")}<input type="date" value={transferDate} onChange={(event) => changeField(setTransferDate, event.target.value)} required /></label>}
          {supplierCash && <>
            {cashPolicyError && <p className="opening-debt-validation" role="alert">{t("openingDebts.cashPolicyError")}</p>}
            {cashReadiness && !cashReadiness.open && <p className="opening-debt-validation" role="alert">{t("openingDebts.DEBT_CASH_SESSION_REQUIRED")}</p>}
            <button type="button" disabled={paying || !cashReadiness?.open} onClick={() => setCounting(true)}>{t("openingDebts.countCash")}{cashReadiness?.requireWithdrawalBreakdown ? " *" : ""}</button>
            {denominations.length > 0 && <span>{t("openingDebts.countedCash")}: {formatAmount(`${countCents / 100n}.${(countCents % 100n).toString().padStart(2, "0")}`)}</span>}
            {cashReadiness?.requireWithdrawalBreakdown && denominations.length === 0 && <p className="opening-debt-validation" role="alert">{t("openingDebts.cashBreakdownRequired")}</p>}
            {cashAuthorization && <SaleOperationAuthorizationFields locale={locale} currentUsername={session.username}
              authorization={cashAuthorization} username={authorizerUsername} password={authorizerPassword} disabled={paying}
              onUsernameChange={(value) => changeField(setAuthorizerUsername, value)}
              onPasswordChange={(value) => changeField(setAuthorizerPassword, value)} />}
          </>}
          {confirming && <p className="opening-debt-confirm">{t(party === "customers" ? "openingDebts.collectionConfirmation" : "openingDebts.paymentConfirmation").replace("{amount}", formatAmount(normalizedAmount)).replace("{party}", selected.partyName || "—")}</p>}
          <button type="submit" className="primary" disabled={!formValid || paying}>{paying ? t("common.loading") : confirming ? t(party === "customers" ? "openingDebts.confirmCollection" : "openingDebts.confirmPayment") : t(party === "customers" ? "openingDebts.reviewCollection" : "openingDebts.reviewPayment")}</button>
        </fieldset></form>}
        {paymentMessage && <p className="opening-debt-message" role={paymentError ? "alert" : "status"}>{paymentMessage}</p>}
      </> : <p className="opening-debt-state">{t("openingDebts.debtSelect")}</p>}</aside></div>
    {counting && <CashDenominationDialog locale={locale} title={t("openingDebts.countCash")}
      denominations={cashReadiness?.withdrawalDenominations} value={denominations}
      onCancel={() => setCounting(false)} onAccept={(rows, total) => {
        setDenominations(rows.filter((row) => row.quantity > 0)); setAmount(total.toFixed(2));
        setConfirming(false); setCounting(false);
      }} />}
  </section>;
}
