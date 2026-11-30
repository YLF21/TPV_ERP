import { describe, expect, it } from "vitest";
import { columnDiff, exportColumns } from "./RecipePanel";
import { businessGroup } from "./workspaceLabels";
import { issueRoute } from "./SimulationWork";
import { readEvidence } from "./DebtEvidencePanel";
import type { MigrationPlan, MigrationSource } from "./types";

const source:MigrationSource={sourceSha256:"A".repeat(64),sourceSchemaVersion:"3.30",sessionId:"tech",tableCount:1,totalRows:1,sourceBytes:10,tables:[{
  name:"articulo",rowCount:1,category:"MASTER",destination:"MASTER",status:"AVAILABLE",
  columns:[{name:"NombreES",masked:false,mappingAllowed:true},{name:"Secreto",masked:true}],
  mappingTargets:[{field:"targetName",label:"targetName",valueType:"TEXT",defaultSourceFields:[],required:true}]}]};
const column={table:"articulo",sourceField:"NombreES",targetField:"targetName"};
const plan:MigrationPlan={version:1,sourceSha256:source.sourceSha256,rules:[{type:"COLUMN_MAPPING",id:"id-private",...column},
  {type:"FIELD_MAPPING",id:"secret",table:"articulo",targetField:"targetComments",constantValue:"PRIVATE_CUSTOMER"},
  {type:"POINTS_TO_LOYALTY",id:"points",table:"punto",pointsField:"Saldo",customerField:"EmpresaID",destination:"LOYALTY",pointsPerUnit:"20",eurosPerUnit:"1"}]};
describe("technician workspace",()=>{
  it("exports only portable schema keys; no hash, identities, literals, selections, statement or rates",()=>{
    expect(exportColumns(source,{...plan,sourceOnlyTables:["country"],debtReconciliationEvidence:{sha256:"x",json:"PRIVATE"}})).toEqual({
      format:"MIGRACION_DATOS_COLUMNAS_V1",schemaVersion:"3.30",columns:[column]});
    expect(exportColumns(source,{...plan,sourceSha256:"other"})).toBeNull();
  });
  it("does not overwrite assignments or unlock unknown/protected columns",()=>{
    expect(columnDiff(source,plan,column)).toBe("same");
    expect(columnDiff(source,{...plan,rules:[]},column)).toBe("add");
    expect(columnDiff(source,plan,{...column,sourceField:"Secreto"})).toBe("incompatible");
    expect(columnDiff(source,{...plan,rules:[{id:"a",type:"FIELD_MAPPING",table:"articulo",targetField:"targetName",sourceField:"Otro"}]},column)).toBe("occupied");
  });
  it("distinguishes resolution from unsupported stock and daily balance source evidence",()=>{
    expect(issueRoute("PRODUCT_IDENTIFIER_COLLISION")).toBe("origin");
    expect(issueRoute("SHARED_PRODUCT_BARCODE_OMITTED")).toBe("origin");
    expect(issueRoute("PRODUCT_TAX_INCLUDED_REQUIRED")).toBe("rules");
    expect(issueRoute("STOCK_PROPERTY_VARIANT_UNSUPPORTED")).toBe("unsupported");
    expect(issueRoute("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION")).toBe("origin");
    expect(businessGroup({...source.tables[0],name:"clientediariototal"})).toBe("balances");
  });
  it("binds a confidential external statement to the source and its exact bytes",async()=>{
    const s=JSON.stringify({format:"MIGRACION_DATOS_DEBT_STATEMENT_V1",sourceSha256:source.sourceSha256,statements:[{}]});
    const bytes=(v:string)=>new TextEncoder().encode(v).buffer;
    expect((await readEvidence(bytes(s),source.sourceSha256)).count).toBe(1);
    expect((await readEvidence(bytes(s),source.sourceSha256)).evidence.sha256).not.toBe((await readEvidence(bytes(s+"\n"),source.sourceSha256)).evidence.sha256);
    await expect(readEvidence(bytes(s),"B".repeat(64))).rejects.toThrow();
    await expect(readEvidence(new ArrayBuffer(512*1024+1),source.sourceSha256)).rejects.toThrow();
  });
});
