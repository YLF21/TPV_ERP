import { useEffect, useState } from "react";
import { messages, migrationIssueHelp } from "./i18n";
import { ImportReceipt } from "./ImportReceipt";
import { partyComplete } from "./ConflictEditor";
import type { ImportResult, Locale, MigrationPlan, MigrationResolution, TargetResult, ReceiptRecovery, RecoveryArguments } from "./types";

type Props = { locale: Locale; plan: MigrationPlan; resolution: MigrationResolution | null; busy: boolean; prepared: boolean;
  onPrepared(value: boolean): void; onRun(action: () => Promise<void>): Promise<void>; onCompleted(): void;
  onStageChange?(stage: "checked" | "unknown" | "review" | "confirmed"): void };
const isUuid = (value: string) => /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
export const recoveryLabels = {
  es: { recover: "Consultar comprobante (solo lectura)", unknown: "Resultado no confirmado. No repita la importación. Consulte el comprobante de esta empresa, tienda y copia.",
    NOT_FOUND: "No se ha encontrado un comprobante coincidente. Esto no acredita una reversión ni permite reintentar; requiere revisión técnica.",
    UNVERIFIABLE: "No se puede verificar el comprobante. Revise la conexión, la empresa, la tienda y la huella con el técnico. No repita la importación.",
    CONFIRMED: "Importación confirmada mediante el comprobante guardado en la tienda.", expired: "La preparación ha caducado. Compruebe y prepare de nuevo antes de importar.",
    identity: "Destino verificado", company: "Empresa", store: "Tienda", database: "Base de datos", schema: "Esquema", remaining: "Segundos restantes", recoveryHelp: "Después de cerrar o perder la respuesta, abra la misma copia y consulte aquí el comprobante. La consulta nunca escribe ni autoriza una nueva carga." },
  en: { recover: "Look up receipt (read only)", unknown: "Outcome unconfirmed. Do not repeat the import. Look up the receipt for this company, store and source.",
    NOT_FOUND: "No matching receipt was found. This does not prove rollback or allow a retry; technical review is required.",
    UNVERIFIABLE: "The receipt cannot be verified. Ask the technician to check connection, company, store and hash. Do not repeat the import.",
    CONFIRMED: "Import confirmed by the receipt saved in the store.", expired: "Preparation expired. Check and prepare again before importing.",
    identity: "Verified destination", company: "Company", store: "Store", database: "Database", schema: "Schema", remaining: "Seconds remaining", recoveryHelp: "After closing or losing the response, open the same source and look up its receipt here. Lookup never writes or authorizes another import." },
  zh: { recover: "查询迁移凭证（只读）", unknown: "结果尚未确认。不要重复导入。请查询此公司、门店和源文件的凭证。",
    NOT_FOUND: "未找到匹配凭证。这并不证明已回滚，也不允许重试；须由技术人员检查。",
    UNVERIFIABLE: "无法验证凭证。请技术人员检查连接、公司、门店和文件哈希。不要重复导入。",
    CONFIRMED: "门店保存的凭证已确认导入完成。", expired: "准备状态已过期。导入前请重新检查并准备。",
    identity: "已验证的目标", company: "公司", store: "门店", database: "数据库", schema: "数据库模式", remaining: "剩余秒数", recoveryHelp: "关闭或丢失响应后，请打开同一源文件并在此查询凭证。查询不写入数据，也不授权再次导入。" },
};

export function TargetPanel({ locale, plan, resolution, busy, prepared, onPrepared, onRun, onCompleted, onStageChange }: Props) {
  const t = messages(locale);
  const r = recoveryLabels[locale];
  const [companyId, setCompanyId] = useState("");
  const [storeId, setStoreId] = useState("");
  const [report, setReport] = useState<TargetResult | null>(null);
  const [completed, setCompleted] = useState<ImportResult | null>(null);
  const [scopeError, setScopeError] = useState(false);
  const [recovery, setRecovery] = useState<ReceiptRecovery | null>(null);
  const [recoveryScope, setRecoveryScope] = useState<RecoveryArguments | null>(null);
  const [recoveryOnly, setRecoveryOnly] = useState(false);
  const [expired, setExpired] = useState(false);
  const [now, setNow] = useState(Date.now());
  const remaining = report?.expiresAt ? Math.max(0, Math.ceil((Date.parse(report.expiresAt) - now) / 1000)) : 0;
  const resolutionsComplete = Boolean(resolution && resolution.parties.every(partyComplete));
  const targetAccepted = Boolean(report?.accepted && resolutionsComplete);
  useEffect(() => {
    let active = true;
    void window.migration?.recoveryContext?.().then((scope) => {
      if (!active || !scope) return;
      setCompanyId(scope.companyId); setStoreId(scope.storeId); setRecoveryScope(scope); setRecoveryOnly(true);
      onStageChange?.("unknown");
    }).catch(() => { if (active) { setRecoveryOnly(true); onStageChange?.("unknown"); } });
    return () => { active = false; };
  }, []);
  useEffect(() => {
    if (!prepared) return;
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [prepared]);
  useEffect(() => {
    if (prepared && report?.expiresAt && (!Number.isFinite(remaining) || remaining <= 0)) {
      setExpired(true); onPrepared(false); onStageChange?.("review");
      // Java releases its lease independently; clear the host token too, without authorizing an import.
      void window.migration?.cancelPrepared?.().catch(() => {});
    }
  }, [prepared, remaining, report?.expiresAt, onPrepared]);
  useEffect(() => { if (!prepared && !completed && !recoveryOnly) { setReport(null); onStageChange?.("review"); } }, [plan, resolution]);
  async function checkOrPrepare(prepare: boolean) {
    if (!window.migration || recoveryOnly || (prepare && !resolutionsComplete)) return;
    if (!isUuid(companyId) || !isUuid(storeId)) { setScopeError(true); return; }
    setScopeError(false);
    await onRun(async () => {
      const args = { companyId, storeId, plan, resolution };
      const result = prepare ? await window.migration!.prepareTarget(args) : await window.migration!.checkTarget(args);
      if (!result) return;
      setExpired(false); setNow(Date.now());
      setReport(result); onPrepared(prepare && resolutionsComplete && result.accepted && Boolean(result.expiresAt));
      if (!result.accepted || !resolutionsComplete) onStageChange?.("review"); else if (!prepare) onStageChange?.("checked");
    });
  }
  async function executeImport() {
    if (recoveryOnly || !resolutionsComplete || !report?.expiresAt || Date.now() >= Date.parse(report.expiresAt)) return;
    await onRun(async () => {
      try {
        const result = await window.migration!.importPrepared();
        if (result) {
          if (result.completed !== true) throw new Error("IMPORT_OUTCOME_UNKNOWN");
          setCompleted(result); onPrepared(false); onStageChange?.("confirmed"); onCompleted();
        }
      } catch (error) {
        onPrepared(false); setReport(null);
        const message = error instanceof Error ? error.message : "";
        const expiredBeforeSend = message.includes("PREPARATION_EXPIRED") || message.includes("PREPARATION_REQUIRED");
        if (expiredBeforeSend) { setExpired(true); onStageChange?.("review"); }
        else if (!message.includes("IMPORT_ROLLED_BACK")) {
          setRecoveryOnly(true); onStageChange?.("unknown");
        } else onStageChange?.("review");
        throw error;
      }
    });
  }
  async function recover() {
    if (!isUuid(companyId) || !isUuid(storeId)) { setScopeError(true); return; }
    setScopeError(false); setRecoveryOnly(true); onStageChange?.("unknown");
    await onRun(async () => {
      let result: ReceiptRecovery;
      try { result = await window.migration!.recoverReceipt(recoveryScope ?? { companyId, storeId, sourceSha256: plan.sourceSha256 }); }
      catch { result = { status: "UNVERIFIABLE", retryAllowed: false }; }
      if (result.status === "CONFIRMED" && result.receipt?.completed === true) {
        setReport(null); setCompleted(result.receipt); onPrepared(false); onStageChange?.("confirmed"); onCompleted();
      } else if (result.status === "CONFIRMED") result = { status: "UNVERIFIABLE", retryAllowed: false };
      setRecovery(result);
    });
  }
  async function cancel() {
    await onRun(async () => { await window.migration!.cancelPrepared(); onPrepared(false); setReport(null); onStageChange?.("review"); });
  }
  return <section className="panel target-panel" aria-labelledby="target-title">
    <div className="section-heading"><div><h2 id="target-title">{t.destination}</h2><p>{t.targetHelp}</p></div></div>
    <div className="target-content"><fieldset disabled={busy || prepared || Boolean(completed)}><legend className="sr-only">{t.destination}</legend><div className="form-grid">
      <label htmlFor="company-id">{t.companyId}<input id="company-id" readOnly={Boolean(recoveryScope)} value={companyId} maxLength={36} spellCheck={false} autoComplete="off" onChange={(event) => { setCompanyId(event.target.value.trim()); setScopeError(false); setReport(null); if(!recoveryOnly) onStageChange?.("review"); }} /></label>
      <label htmlFor="store-id">{t.storeId}<input id="store-id" readOnly={Boolean(recoveryScope)} value={storeId} maxLength={36} spellCheck={false} autoComplete="off" onChange={(event) => { setStoreId(event.target.value.trim()); setScopeError(false); setReport(null); if(!recoveryOnly) onStageChange?.("review"); }} /></label>
    </div>{scopeError && <p role="alert" className="error">{t.targetScopeInvalid}</p>}
      <div className="target-actions"><button type="button" disabled={recoveryOnly} onClick={() => void checkOrPrepare(false)}>{t.checkTarget}</button>
        <button type="button" className="primary" disabled={recoveryOnly || !targetAccepted || expired} onClick={() => void checkOrPrepare(true)}>{t.prepareTarget}</button></div>
    </fieldset>
    {targetAccepted && report?.target?.companyId && report.target.storeId && <section aria-label={r.identity}><h3>{r.identity}</h3><dl className="verified-destination">
      <dt>{r.company}</dt><dd>{report.target.companyName} — <code>{report.target.companyId}</code></dd>
      <dt>{r.store}</dt><dd>{report.target.storeName || "—"} — <code>{report.target.storeId}</code></dd>
      <dt>{r.database}</dt><dd>{report.target.database}</dd><dt>{r.schema}</dt><dd>{report.target.schema}{report.preflight?.actualSchemaVersion ? " · V"+report.preflight.actualSchemaVersion : ""}</dd>
    </dl></section>}
    {expired && <p role="alert" className="state-warning">{r.expired}</p>}
    {!completed && <div className="receipt-recovery"><p className="help-text">{r.recoveryHelp}</p>
      {recoveryOnly && !recovery && <p role="alert" className="state-warning">{r.unknown}</p>}
      <p>SHA-256: <code>{recoveryScope?.sourceSha256 ?? plan.sourceSha256}</code></p>
      <button type="button" disabled={busy || prepared} onClick={() => void recover()}>{r.recover}</button>
    </div>}
    {recovery && <p role="status" className={recovery.status === "CONFIRMED" ? "result-ok" : "state-warning"}>{r[recovery.status]}</p>}
    {report && !prepared && !completed && <p className={targetAccepted ? "result-ok" : "result-blocked"}>{targetAccepted ? t.targetOk : t.targetBlocked}</p>}
    {!completed && report?.preflight && <div className="table-scroll"><table className="data-table"><thead><tr><th>{t.targetCheck}</th><th>{t.status}</th><th>{t.value}</th></tr></thead><tbody>
      {report.preflight.checks.map((check) => <tr key={check.code}><td>{check.code}{migrationIssueHelp(locale, check.code) && <small>{migrationIssueHelp(locale, check.code)}</small>}</td><td className={check.passed ? "" : "state-warning"}>{check.passed ? t.passed : t.failed}</td><td>{check.observed ?? "—"}</td></tr>)}
    </tbody></table></div>}
    {!completed && !report?.accepted && !!report?.simulation?.issues.length && <div className="table-scroll"><table className="data-table"><thead><tr><th>{t.issue}</th><th>{t.count}</th></tr></thead><tbody>
      {report.simulation.issues.map((issue) => <tr key={issue.code}><td>{issue.code}{migrationIssueHelp(locale, issue.code) && <small>{migrationIssueHelp(locale, issue.code)}</small>}</td><td>{issue.count}</td></tr>)}</tbody></table></div>}
    {prepared && report && <div className="prepared-state"><p className="result-ok">{t.backupReady}</p><p>{t.expires}: {report.expiresAt ? new Date(report.expiresAt).toLocaleString(locale) : "—"}</p><p>{r.remaining}: {remaining}</p>
      <p className="help-text">{t.preparedHelp}</p>{report.manifest && <p>{t.backupToken}: <code>{report.manifest.backupToken}</code></p>}
      <div className="target-actions"><button type="button" disabled={busy} onClick={() => void cancel()}>{t.cancelPrepared}</button><button type="button" className="primary" disabled={busy || !resolutionsComplete || remaining <= 0 || expired || recoveryOnly} onClick={() => void executeImport()}>{t.importPrepared}</button></div>
    </div>}
    {completed && <div className="completed-state"><div role="status"><p className="result-ok">{t.importComplete}</p><p>{t.migrationId}: <code>{completed.migrationId}</code></p>{completed.backupToken && <p>{t.backupToken}: <code>{completed.backupToken}</code></p>}</div>
      <ImportReceipt locale={locale} result={completed} /></div>}
    </div>
  </section>;
}
