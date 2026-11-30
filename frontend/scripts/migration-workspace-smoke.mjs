import assert from "node:assert/strict";
import fs from "node:fs/promises";
import path from "node:path";
import {fileURLToPath} from "node:url";
import {_electron as electron, expect as baseExpect} from "@playwright/test";

// Additional read-only-destination check using only the synthetic fixture from the packaged suite.
const frontend=path.resolve(path.dirname(fileURLToPath(import.meta.url)),".."),qa=path.join(frontend,"output","playwright");
const fixture=path.resolve(process.argv[2]??"");
assert.equal(path.dirname(path.dirname(fixture)),qa);assert.match(path.basename(path.dirname(fixture)),/^migration-packaged-[0-9]+$/);
assert.equal(path.basename(fixture),"synthetic-source.BHB");
const out=await fs.mkdtemp(path.join(qa,"workspace-")),profile=path.join(out,"profile");await fs.mkdir(profile);
const companyFreeEnv=Object.fromEntries(["SystemRoot","WINDIR","TEMP","TMP","PATH","USERPROFILE","APPDATA","LOCALAPPDATA"].map(k=>[k,process.env[k]]).filter(([,v])=>v));
const app=await electron.launch({executablePath:path.join(frontend,"output","technician","migration","win-unpacked","Migración de datos.exe"),
  env:{...companyFreeEnv,TPV_MIGRATION_PROFILE_DIRECTORY:profile},timeout:60000});
const expect=baseExpect.configure({timeout:60000});
try{
  await app.evaluate(({dialog},{fixture,out})=>{
    const p=process.getBuiltinModule("path");
    dialog.showOpenDialog=async (_window,o)=>({canceled:false,filePaths:[o.title==="Abrir copia local" ? fixture : o.title==="Plantilla de columnas" ? p.join(out,"migracion-columnas.json") : (()=>{throw Error("Unexpected dialog")})()]});
    dialog.showSaveDialog=async(_window,o)=>{if(!["migracion-columnas.json","migracion-cobertura.json"].includes(o.defaultPath))throw Error("Unexpected save");
      return {canceled:false,filePath:p.join(out,o.defaultPath)};};
    dialog.showMessageBox=async(_window,o)=>{if(!o.buttons?.includes("Descartar cambios"))throw Error("Unexpected confirmation");return {response:o.buttons.indexOf("Descartar cambios")};};
  },{fixture,out});
  const page=await app.firstWindow(); page.setDefaultTimeout(60000);
  const open=()=>page.getByRole("button",{name:"Abrir copia",exact:true}).first().click();
  await open();
  const matrix=page.locator("summary").filter({hasText:"Cobertura de la copia"});await matrix.click();
  await page.getByRole("button",{name:"Guardar matriz de cobertura…"}).click();await expect(page.getByText("Matriz guardada")).toBeVisible();
  const coverage=JSON.parse(await fs.readFile(path.join(out,"migracion-cobertura.json"),"utf8"));
  assert.equal(coverage.tableCount,coverage.tables.length);assert.equal(coverage.tables.find(t=>t.table==="articulo").rows,10000);
  assert.ok(coverage.tables.every(t=>t.columns.every(c=>c.disposition && !("value" in c))));
  await matrix.click();
  const box=page.getByRole("combobox",{name:/Atributo en el ERP: /}).filter({has:page.locator('option[value="targetName"]')}).first();
  const field=(await box.getAttribute("aria-label")).split(": ")[1];
  await box.selectOption("targetName");await expect(page.locator(".status-bar")).toContainText("sin guardar",{ignoreCase:true});
  const rules=()=>page.locator(".section-nav").getByRole("button",{name:/^Conversiones/}).click();
  await rules();await page.getByText("Plantilla de columnas",{exact:true}).click();
  await page.getByRole("button",{name:"Guardar equivalencias…"}).click();await expect(page.getByText("Plantilla guardada")).toBeVisible();
  assert.deepEqual(JSON.parse(await fs.readFile(path.join(out,"migracion-columnas.json"),"utf8")),{
    format:"MIGRACION_DATOS_COLUMNAS_V1",schemaVersion:"3.30",columns:[{table:"articulo",sourceField:field,targetField:"targetName"}]});
  await open();await expect(page.getByRole("heading",{name:"articulo",exact:true})).toBeVisible();
  await rules();await page.getByText("Plantilla de columnas",{exact:true}).click();await page.getByRole("button",{name:"Revisar plantilla…"}).click();
  const apply=page.getByRole("button",{name:"Aplicar equivalencias nuevas (1)"});await expect(apply).toBeVisible();
  await page.screenshot({path:path.join(out,"plantilla.png")});await apply.click();
  await page.getByRole("button",{name:"Datos de origen",exact:true}).click();await expect(page.getByRole("combobox",{name:"Atributo en el ERP: "+field,exact:true})).toHaveValue("targetName");
  await page.screenshot({path:path.join(out,"datos.png")});
  console.log("WORKSPACE_UI_VERIFIED "+out);
}finally{await app.close();}
