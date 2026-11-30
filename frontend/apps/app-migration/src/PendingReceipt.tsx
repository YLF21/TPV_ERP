import { useEffect, useState } from "react";
import type { Locale, RecoveryArguments, ReceiptRecovery } from "./types";
import { recoveryLabels } from "./TargetPanel";
import { ImportReceipt } from "./ImportReceipt";
import { messages } from "./i18n";

// An interrupted run must remain verifiable even if its source file is offline.
export function PendingReceipt({locale,onStage,run}: {locale:Locale;onStage(s:"unknown"|"confirmed"):void;run(fn:()=>Promise<void>):Promise<void>}) {
  const [scope,setScope]=useState<RecoveryArguments|null>(null);
  const [result,setResult]=useState<ReceiptRecovery|null>(null);
  const [busy,setBusy]=useState(false);
  useEffect(()=>{
    let live=true;
    void window.migration?.recoveryContext?.().then(x=>{if(live && x){setScope(x);onStage("unknown");}}).catch(()=>{if(live){setResult({status:"UNVERIFIABLE",retryAllowed:false});onStage("unknown");}});
    return ()=>{live=false;};
  },[onStage]);
  const t=recoveryLabels[locale];
  if(!scope && !result) return null;
  return <section className="panel pending-receipt" aria-label={t.recover}>
    <h2>{t.recover}</h2>{scope && !result && <p role="alert">{t.unknown}</p>}
    {scope && <p>{t.company}: <code>{scope.companyId}</code> · {t.store}: <code>{scope.storeId}</code></p>}
    {result && <p role="status">{t[result.status]}</p>}
    {result?.receipt?.completed && result.status==="CONFIRMED" ? <><p>{messages(locale).migrationId}: <code>{result.receipt.migrationId}</code></p><ImportReceipt locale={locale} result={result.receipt}/></> :
      scope && <button type="button" disabled={busy} onClick={()=>{setBusy(true);void run(async()=>{
        try {const r=await window.migration!.recoverReceipt(scope);
          setResult(r.status==="CONFIRMED" && !r.receipt?.completed ? {status:"UNVERIFIABLE",retryAllowed:false} : r);
          if(r.status==="CONFIRMED" && r.receipt?.completed)onStage("confirmed");
        }catch{setResult({status:"UNVERIFIABLE",retryAllowed:false});}finally{setBusy(false);}
      });}}>{t.recover}</button>}
  </section>;
}
