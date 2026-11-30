// Read and classify an archive using the packaged engine. No destination credentials or connection.
import fs from "node:fs/promises";
import { createReadStream } from "node:fs";
import { createHash } from "node:crypto";
import path from "node:path";
import { fileURLToPath } from "node:url";
import protocol from "../desktop/migration-protocol.cjs";

const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),"..");
const resources=path.join(root,"output","technician","migration","win-unpacked","resources");
const java=path.join(resources,"runtime","bin","java.exe"),jar=path.join(resources,"engine","migracion-datos.jar");
const source=process.env.TPV_ERP_MIGRATION_TEST_ARCHIVE, output=process.argv[2];
if (!source || !path.isAbsolute(source) || !output || !path.isAbsolute(output) || path.extname(output).toLowerCase()!==".json") throw new Error("Specify a local input archive via the test environment and a new absolute output JSON path.");
const environment=Object.fromEntries(["SystemRoot","WINDIR","TEMP","TMP","PATH"].map(key=>[key,process.env[key]]).filter(([,v])=>v));
const engine=new protocol.MigrationProtocolClient({java,jar,cwd:resources,environment});
try {
  const s=await engine.request("OPEN",{source});
  const report=protocol.sourceCoverageReport(s);
  if(!s.sourceSchemaVersion || report.tables.length!==s.tableCount || report.tables.some(t=>!t.status || t.columns.some(c=>!c.disposition))) throw Error("Incomplete schema classification");
  await fs.writeFile(output,JSON.stringify(report,null,2)+"\n",{flag:"wx",mode:0o600});
  const statuses={};
  for(const t of report.tables) statuses[t.status]=(statuses[t.status]??0)+1;
  console.log(JSON.stringify({tables:s.tableCount,fields:report.tables.reduce((n,t)=>n+t.columns.length,0),indexedRows:s.totalRows,scannedRows:s.scannedRows,countedExcludedRows:s.countedExcludedRows,
    products:s.tables.find(t=>t.name==="articulo")?.rowCount,statuses}));
  if (process.argv.includes("--simulate")) {
    const sim=await engine.request("SIMULATE",{plan:{version:1,sourceSha256:s.sourceSha256,rules:[]}});
    console.log(JSON.stringify({accepted:sim.accepted,counts:sim.counts,pendingResolutions:sim.pendingResolutions,
      validationBlocking:sim.validationBlocking,issues:sim.issues.map(i=>({code:i.code,count:i.count,severity:i.severity}))}));
  }
  const hash=createHash("sha256");
  for await (const chunk of createReadStream(source)) hash.update(chunk);
  if(hash.digest("hex").toUpperCase()!==s.sourceSha256.toUpperCase()) throw Error("Source changed during inspection");
  console.log("SOURCE_UNCHANGED");
} finally {await engine.closeGracefully(30000);}
