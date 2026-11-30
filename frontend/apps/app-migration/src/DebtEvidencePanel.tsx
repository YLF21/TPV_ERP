import { useState } from "react";
import type { Locale, MigrationPlan } from "./types";

const text = {
  es: {title:"Contrastar deudas con un extracto", help:"Solo si el resumen es un saldo pendiente al mismo corte. Adjunte un extracto técnico documentado por tercero, fecha y documentos. No se creará deuda a partir del resumen. El extracto es confidencial y quedará en el plan de esta copia, nunca en plantillas ni en el informe de entrega.",
    select:"Seleccionar extracto JSON", attach:"Adjuntar al plan y volver a simular", remove:"Retirar extracto del plan", attached:"Extracto adjunto", preview:"Justificantes en el archivo", invalid:"El extracto no es válido, supera 512 KiB o corresponde a otra copia. No se ha modificado el plan."},
  en: {title:"Reconcile debts against a statement", help:"Only when the summary represents an outstanding balance at the same cut-off. Attach a documented technician statement by party, date and document. Summaries never create debts. The confidential statement stays in this backup’s plan, never in templates or handover reports.",
    select:"Choose JSON statement", attach:"Attach to plan for a new simulation", remove:"Remove statement from plan", attached:"Statement attached", preview:"Statements in file", invalid:"Invalid statement, larger than 512 KiB or for another backup. The plan has not changed."},
  zh: {title:"用对账单核对欠款", help:"仅当汇总明确代表同一截止日期的未结余额时使用。请附上按往来单位、日期和单据列示的对账依据。汇总不会生成欠款。保密对账单仅保存在当前备份的方案中，不会进入模板或交付报告。",
    select:"选择 JSON 对账单", attach:"附加至方案后重新模拟", remove:"从方案移除对账单", attached:"已附加对账单", preview:"文件内对账项", invalid:"文件无效、超过 512 KiB 或属于其他备份。方案未更改。"},
};
export async function readEvidence(bytes:ArrayBuffer, sourceHash:string) {
  if (!bytes.byteLength || bytes.byteLength>512*1024) throw Error("SIZE");
  const json=new TextDecoder("utf-8",{fatal:true,ignoreBOM:true}).decode(bytes);
  const value=JSON.parse(json);
  if(value?.format!=="MIGRACION_DATOS_DEBT_STATEMENT_V1" || typeof value.sourceSha256!=="string" || value.sourceSha256.toUpperCase()!==sourceHash.toUpperCase()
    || !Array.isArray(value.statements) || !value.statements.length) throw Error("FORMAT");
  const digest=await crypto.subtle.digest("SHA-256",bytes);
  return {evidence:{json,sha256:Array.from(new Uint8Array(digest),x=>x.toString(16).padStart(2,"0")).join("").toUpperCase()},count:value.statements.length};
}
export function DebtEvidencePanel({locale,plan,disabled,apply,run}:{locale:Locale;plan:MigrationPlan;disabled:boolean;
  apply(p:MigrationPlan):void;run(fn:()=>Promise<void>):Promise<void>}) {
  const t=text[locale];
  const [draft,setDraft]=useState<Awaited<ReturnType<typeof readEvidence>>|null>(null);
  const [invalid,setInvalid]=useState(false);
  return <details className="work-details"><summary>{t.title}</summary><p>{t.help}</p>
    {plan.debtReconciliationEvidence && <p>{t.attached} · SHA-256 <code>{plan.debtReconciliationEvidence.sha256}</code> <button type="button" disabled={disabled} onClick={()=>{
      const {debtReconciliationEvidence:_old,...rest}=plan;setDraft(null);setInvalid(false);apply(rest);
    }}>{t.remove}</button></p>}
    <label>{t.select} <input type="file" accept=".json,application/json" disabled={disabled} onChange={e=>{
      const file=e.target.files?.[0]; e.target.value="";setDraft(null);setInvalid(false);
      if(file) void run(async()=>{try{if(file.size>512*1024) throw Error("SIZE");setDraft(await readEvidence(await file.arrayBuffer(),plan.sourceSha256));}catch{setInvalid(true);}});
    }}/></label>{invalid && <p role="alert">{t.invalid}</p>}
    {draft && <p>{t.preview}: {draft.count} · SHA-256 <code>{draft.evidence.sha256}</code> <button type="button" disabled={disabled} onClick={()=>{
      apply({...plan,debtReconciliationEvidence:draft.evidence});setDraft(null);
    }}>{t.attach}</button></p>}</details>;
}
