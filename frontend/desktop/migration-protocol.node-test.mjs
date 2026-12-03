import { describe, it } from "node:test";
import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";
import protocol from "./migration-protocol.cjs";

const { MigrationProtocolClient, validatePlanDocument, validateRendererCommand, validateTargetArguments,
  assertTrustedSender, childEnvironment } = protocol;

it("binds fiscal decisions to literal selected rows and restricts review IPC",()=>{
  const d={primary:"cliente:1",members:["cliente:1","cliente:2"],legalName:"Cliente de prueba",documentType:"NIF",documentNumber:"B12345674"};
  const plan={version:1,sourceSha256:"A".repeat(64),rules:[],partyReviews:[d]};
  assert.doesNotThrow(()=>validateRendererCommand("PARTY_REVIEW",{plan,page:0,size:50,validateMembers:d.members}));
  for(const invalid of [{...d,members:["cliente:1","proveedor:3"]},{...d,members:["cliente:1","cliente:1"]},{...d,extra:"not allowed"}])
    assert.throws(()=>validateRendererCommand("PARTY_REVIEW",{plan:{...plan,partyReviews:[invalid]}}));
  assert.throws(()=>validateRendererCommand("PARTY_REVIEW",{plan,validateMembers:["cliente:1","cliente:1"]}));
  assert.throws(()=>validateRendererCommand("PARTY_REVIEW",{plan,size:201}));
});
const hash = "A".repeat(64);
const document = () => ({ format: "MIGRACION_DATOS_PLAN_V1", plan: { version: 1, sourceSha256: hash, rules: [] }, resolution: null });

it("open-price bootstrap is a strict per-backup plan decision", () => {
  const value = document();
  const item = { rowId: "articulo:1", sourceCode: "0", sourceName: "ARTICULO TEMPORAL", targetTaxPercent: "7.00" };
  assert.deepEqual(validatePlanDocument({ ...value, plan: { ...value.plan, openPriceBootstrap: item } }).plan.openPriceBootstrap, item);
  assert.deepEqual(validatePlanDocument({ ...value, plan: { ...value.plan, openPriceBootstrap: { ...item, rowId: "articulo:42" } } }).plan.openPriceBootstrap?.rowId, "articulo:42");
  for (const invalid of [{ ...item, rowId: "articulo:0" }, { ...item, rowId: "stock:2" }, { ...item, sourceCode: "00" },
    { ...item, sourceName: " " }, { ...item, sourceName: " ARTICULO TEMPORAL" },
    { ...item, targetTaxPercent: "" }, { ...item, targetTaxPercent: "7" }, { ...item, targetTaxPercent: "100.01" },
    { ...item, targetTaxPercent: "7.001" }, { ...item, extra: true }]) {
    assert.throws(() => validatePlanDocument({ ...value, plan: { ...value.plan, openPriceBootstrap: invalid } }), /MIGRATION_PLAN_INVALID/);
  }
});

it("accepts only optional ISO-2 customer country conversions across plan and command boundaries", () => {
  const base = document();
  for (const country of ["ES", "FR", "CN", "", null]) {
    const plan = { ...base.plan, conversions: { customerDefaultCountry: country } };
    assert.deepEqual(validatePlanDocument({ ...base, plan }).plan, plan);
    assert.doesNotThrow(() => validateRendererCommand("SIMULATE", { plan }));
    assert.doesNotThrow(() => validateTargetArguments({ companyId: "11111111-1111-1111-1111-111111111111",
      storeId: "22222222-2222-2222-2222-222222222222", plan }));
  }
  for (const conversions of [false, [], "ES", { customerDefaultCountry: "es" }, { customerDefaultCountry: "UK" },
    { customerDefaultCountry: "EU" }, { customerDefaultCountry: "ZZ" }, { customerDefaultCountry: 12 },
    { customerDefaultCountry: "ES", supplierDefaultCountry: "ES" }]) {
    assert.throws(() => validatePlanDocument({ ...base, plan: { ...base.plan, conversions } }), /MIGRATION_PLAN_INVALID/);
  }
  assert.deepEqual(validatePlanDocument({ ...base, plan: { ...base.plan, conversions: null } }).plan.conversions, null);
});

it("round-trips explicit typo exclusions without overlapping customer decisions or legacy omissions", () => {
  const d = { primary: "cliente:3", members: ["cliente:3"], legalName: "Fixture", documentType: "CIF", documentNumber: "B00000000" };
  const value = document();
  const plan = { ...value.plan, sourceOnlyParties: { cliente: [1], proveedor: [2] }, partyReviews: [d], sourceOnlyTypoCustomers: [2, 5] };
  assert.deepEqual(validatePlanDocument({ ...value, plan }).plan, plan);
  assert.doesNotThrow(() => validateRendererCommand("PARTY_REVIEW", { plan }));
  for (const invalid of [null, {}, ["2"], [1], [3], [-1], [0], [2, 2], [1.5], [Number.MAX_SAFE_INTEGER+1]]) {
    assert.throws(() => validatePlanDocument({ ...value, plan: { ...plan, sourceOnlyTypoCustomers: invalid } }), /MIGRATION_PLAN_INVALID/);
  }
});

it("keeps document lookup separate from approval and prevents overlapping history-only rows", () => {
  const d={primary:"cliente:3",members:["cliente:3","cliente:5"],legalName:"Fixture",documentType:"CIF",documentNumber:"B00000000",mergeIntoExisting:true};
  const value=document(), plan={...value.plan, sourceOnlyParties:{cliente:[8]}, sourceOnlyTypoCustomers:[7], historyOnlyCustomers:[4],partyReviews:[d]};
  assert.deepEqual(validatePlanDocument({...value,plan}).plan,plan);
  assert.doesNotThrow(()=>validateRendererCommand("PARTY_REVIEW",{plan,targetDocumentNumber:"B-00000000"}));
  for(const invalid of [null,{},[4,4],[3],[7],[8],["4"],[0],[-2]]) {
    assert.throws(()=>validatePlanDocument({...value,plan:{...plan,historyOnlyCustomers:invalid}}),/MIGRATION_PLAN_INVALID/);
  }
  for(const edit of [{mergeIntoExisting:false},{mergeIntoExisting:"true"},{members:["cliente:3"]},
    {primary:"proveedor:3",members:["proveedor:3","proveedor:5"]}]) {
    assert.throws(()=>validatePlanDocument({...value,plan:{...plan,partyReviews:[{...d,...edit}]}}),/MIGRATION_PLAN_INVALID/);
  }
  for(const args of [{targetDocumentNumber:""},{targetDocumentNumber:".- "},{targetDocumentNumber:"*"},
    {targetDocumentNumber:"B".repeat(65)},{targetDocumentNumber:42},{targetDocumentNumber:"B00000000",size:3},
    {targetDocumentNumber:"B00000000",validateMembers:d.members}]) {
    assert.throws(()=>validateRendererCommand("PARTY_REVIEW",{plan,...args}),/MIGRATION_COMMAND_REJECTED/);
  }
});

function harness() {
  const child = new EventEmitter();
  child.stdin = new PassThrough(); child.stdout = new PassThrough(); child.stderr = new PassThrough();
  let kills = 0;
  child.kill = () => { kills++; };
  let command;
  child.stdin.on("data", (data) => { command = JSON.parse(data.toString("utf8")); });
  const client = new MigrationProtocolClient({ java: "java", jar: "engine.jar", environment: {}, spawnProcess: () => child, timeoutMs: 5000 });
  return { child, client, request: () => command, kills: () => kills };
}

describe("migration desktop boundary", () => {
  it("allows structural column recipes only and rejects protected columns on export", () => {
    const col={table:"articulo",sourceField:"NombreES",targetField:"targetName"};
    const template={format:"MIGRACION_DATOS_COLUMNAS_V1",schemaVersion:"3.30",columns:[col]};
    const schema={sourceSchemaVersion:"3.30",tables:[{name:"articulo",status:"AVAILABLE",columns:[{name:"NombreES",mappingAllowed:true,masked:false}],mappingTargets:[{field:"targetName"}]}]};
    assert.deepEqual(protocol.validateMappingTemplate(template,schema),template);
    for(const bad of [{...template,sourceSha256:hash},{...template,columns:[{...col,constantValue:"person"}]},
      {...template,columns:[col,col]},{...template,columns:[{...col,sourceField:"private"}]}]) assert.throws(()=>protocol.validateMappingTemplate(bad,schema));
    assert.throws(()=>protocol.validateMappingTemplate(template,{...schema,sourceSchemaVersion:"4.0"}));
  });
  it("only accepts row references belonging to the requested table",()=>{
    const args={table:"articulo",page:0,size:50};
    assert.doesNotThrow(()=>validateRendererCommand("ROWS",{...args,sourceRowId:"articulo:123"}));
    assert.throws(()=>validateRendererCommand("ROWS",{...args,sourceRowId:"vale:1"}));
  });
  it("exports all schema fields but never examples, paths, hashes or record data",()=>{
    const report=protocol.sourceCoverageReport({sourceSchemaVersion:"3.30",sourceSha256:"PRIVATE",tableCount:1,
      tables:[{name:"example",status:"EXCLUDED",scopeStatus:"EXCLUDED",rowCountKnown:false,rowCount:0,
        source:"PRIVATE",columns:[{name:"Sample",disposition:"EXCLUDED",masked:true,mappingAllowed:true,example:"PRIVATE"}]}]});
    assert.equal(report.tables[0].rows,null);
    assert.equal(report.tables[0].columns[0].assignable,false);
    assert.doesNotMatch(JSON.stringify(report),/PRIVATE/);
  });
  it("scopes receipt recovery by UUIDs and hash without accepting secrets or a write command", () => {
    const args = { companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222", sourceSha256: hash };
    assert.deepEqual(protocol.validateRecoveryArguments(args), args);
    assert.throws(() => protocol.validateRecoveryArguments({ ...args, password: "private" }));
    assert.throws(() => protocol.validateRecoveryArguments({ ...args, sourceSha256: "wrong" }));
    assert.throws(() => validateRendererCommand("RECOVER_RECEIPT", args));
    assert.throws(() => protocol.validateRecoveryArguments({ ...args, expectedMigrationId: args.companyId }));
  });
  it("does not unlock an unknown attempt using an older clone receipt or different plan", () => {
    const ticket = { companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222",
      sourceSha256: hash, expectedPlanSha256: "B".repeat(64), expectedMigrationId: "33333333-3333-3333-3333-333333333333" };
    const receipt = { completed: true, sourceSha256: hash, planSha256: "B".repeat(64), migrationId: ticket.expectedMigrationId };
    assert.deepEqual(protocol.validateRecoveryArguments(ticket), ticket);
    assert.equal(protocol.matchesPendingReceipt(ticket, receipt), true);
    assert.equal(protocol.matchesPendingReceipt(ticket, { ...receipt, migrationId: ticket.storeId }), false);
    assert.equal(protocol.matchesPendingReceipt(ticket, { ...receipt, planSha256: "C".repeat(64) }), false);
    assert.equal(protocol.matchesPendingReceipt({ ...ticket, expectedMigrationId: undefined }, receipt), false);
  });
  it("exports only aggregate receipt fields, exact decimal text and a no-retry checklist", () => {
    const report = protocol.aggregateReceiptReport({ completed: true, migrationId: "11111111-1111-1111-1111-111111111111", sourceSha256: hash,
      planSha256: hash, password: "private credential", name: "private person", reconciliation: { estado: "COMPLETADA", finalizadoEn: "2026-11-25T12:00:00Z",
        reconciliaciones: [{ ambito: "PRODUCTOS", registrosOrigen: 1, registrosImportados: 1, registrosOmitidos: 0,
          totalOrigen: "9007199254740993.123456789", totalImportado: "9007199254740993.123456789", resultadoCodigo: null, sourceRow: "private row" }] } });
    assert.equal(report.retryAllowed, false); assert.equal(report.reconciliation[0].sourceTotal, "9007199254740993.123456789");
    assert.ok(report.checklist.includes("DO_NOT_REPEAT_IMPORT"));
    assert.doesNotMatch(JSON.stringify(report), /private|password|sourceRow/);
    assert.throws(() => protocol.aggregateReceiptReport({ completed: false }));
  });
  it("rejects path-bearing and write commands from the renderer command API", () => {
    assert.throws(() => validateRendererCommand("OPEN", { source: "C:/private/backup" }));
    assert.throws(() => validateRendererCommand("IMPORT", { confirm: true }));
    assert.throws(() => validateRendererCommand("ROWS", { table: "articulo", page: 0, size: 50, source: "private" }));
    assert.throws(() => validateRendererCommand("ROWS", { table: "articulo", page: -1, size: 50 }));
    assert.doesNotThrow(() => validateRendererCommand("ROWS", { table: "articulo", page: 0, size: 50, plan: document().plan }));
  });
  it("binds plan and resolution hashes and rejects duplicate rule identifiers", () => {
    assert.equal(validatePlanDocument(document()).plan.sourceSha256, hash);
    assert.throws(() => validatePlanDocument({ ...document(), resolution: { sourceSha256: "B".repeat(64) } }));
    const value = document();
    const rule = { id: "same", table: "articulo", type: "PRODUCT_IDENTIFIER", mode: "SWAP" };
    value.plan.rules.push(rule, rule);
    assert.throws(() => validatePlanDocument(value));
  });
  it("accepts only six unique literal source-only table names in a copy-bound V1 plan", () => {
    const names = ["country", "documentono", "hanzipinyin", "informeespecial", "inventariodocstock", "tablapropiedad"];
    assert.deepEqual(validatePlanDocument({ ...document(), plan: { ...document().plan, sourceOnlyTables: names } }).plan.sourceOnlyTables, names);
    assert.doesNotThrow(() => validatePlanDocument({ ...document(), plan: { ...document().plan, sourceOnlyTables: [] } }));
    for (const sourceOnlyTables of ["country", null, {}, ["country", "country"], ["Country"], ["ticket"], [1], [...names, "extra"]]) {
      assert.throws(() => validatePlanDocument({ ...document(), plan: { ...document().plan, sourceOnlyTables } }));
    }
    assert.doesNotThrow(() => validateRendererCommand("SIMULATE", { plan: { ...document().plan, sourceOnlyTables: ["country"] } }));
  });
  it("preserves only unique positive safe party ordinals in a copy-bound plan across all command paths", () => {
    const plan = { ...document().plan, sourceOnlyParties: { cliente: [1, 3], proveedor: [2] } };
    assert.deepEqual(validatePlanDocument({ ...document(), plan }).plan.sourceOnlyParties, plan.sourceOnlyParties);
    for (const command of ["ROWS", "SIMULATE", "RESOLUTIONS"]) {
      const args = command === "ROWS" ? { table: "cliente", page: 0, size: 50, plan } : { plan };
      assert.doesNotThrow(() => validateRendererCommand(command, args));
    }
    assert.doesNotThrow(() => validateTargetArguments({ companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222", plan }));
    for (const sourceOnlyParties of [null, [], {}, { cliente: null }, { otro: [1] }, { cliente: [0] },
      { proveedor: [-1] }, { cliente: [1.5] }, { cliente: ["1"] }, { cliente: [1, 1] },
      { proveedor: [Number.MAX_SAFE_INTEGER + 1] }]) {
      assert.throws(() => validatePlanDocument({ ...document(), plan: { ...document().plan, sourceOnlyParties } }));
    }
  });
  it("rejects target secrets and validates UUID scope", () => {
    const args = { companyId: "11111111-1111-1111-1111-111111111111", storeId: "22222222-2222-2222-2222-222222222222", plan: document().plan };
    assert.doesNotThrow(() => validateTargetArguments(args));
    assert.throws(() => validateTargetArguments({ ...args, password: "private" }));
    assert.throws(() => validateTargetArguments({ ...args, storeId: "other" }));
  });
  it("round-trips one source-bound address component but rejects broader or duplicate omissions", () => {
    const rule = { id:"omit", type:"ADDRESS_FIELD_OMISSION", table:"cliente", sourceField:"Pais", targetField:"targetCountry", expectedValue:"ABCDE", selection:{rowIds:["cliente:7"]} };
    const doc = (...rules) => ({ ...document(), plan:{...document().plan, rules} });
    assert.deepEqual(validatePlanDocument(doc(rule)),doc(rule));
    for (const patch of [{selection:{}},{selection:{rowIds:["cliente:7","cliente:8"]}},
      {selection:{rowIds:["proveedor:7"]}},{selection:{rowIds:["cliente:7"],query:"A"}},
      {sourceField:"Provincia"},{targetField:"targetName"},{expectedValue:""},{constantValue:"ES"}]) {
      assert.throws(() => validatePlanDocument(doc({...rule,...patch})));
    }
    assert.throws(() => validatePlanDocument(doc(rule,{...rule,id:"second"})));
  });
  it("preserves column attribute assignments in saved plans and row requests", () => {
    const value = document();
    value.plan.rules.push({ id: "name", table: "articulo", type: "COLUMN_MAPPING", sourceField: "NombreCN", targetField: "targetName" });
    assert.deepEqual(validatePlanDocument(JSON.parse(JSON.stringify(value))), value);
    assert.doesNotThrow(() => validateRendererCommand("ROWS", { table: "articulo", page: 0, size: 50, plan: value.plan }));
  });
  it("only accepts IPC from the exact main frame and page", () => {
    const frame = { url: "file:///app/index.html" };
    const webContents = { mainFrame: frame };
    const window = { isDestroyed: () => false, webContents };
    assert.doesNotThrow(() => assertTrustedSender({ sender: webContents, senderFrame: frame }, window, frame.url));
    assert.throws(() => assertTrustedSender({ sender: webContents, senderFrame: { url: frame.url } }, window, frame.url));
    assert.throws(() => assertTrustedSender({ sender: webContents, senderFrame: frame }, window, "file:///other/index.html"));
    assert.throws(() => assertTrustedSender({ sender: {}, senderFrame: frame }, window, frame.url));
  });
  it("strips unrelated environment values including Java option injection", () => {
    const env = childEnvironment({ TPV_DB_PASSWORD: "secret", PATH: "runtime", JAVA_TOOL_OPTIONS: "-javaagent:private.jar", NODE_OPTIONS: "--inspect", OTHER_SECRET: "value", TPV_MIGRATION_PROFILE_DIRECTORY: "C:/isolated" });
    assert.deepEqual(env, { TPV_DB_PASSWORD: "secret", PATH: "runtime" });
  });
});

describe("migration JSON line protocol", () => {
  it("reassembles split UTF-8 replies without leaking diagnostics", async () => {
    const { child, client, request } = harness();
    const result = client.request("TABLES");
    const reply = Buffer.from(JSON.stringify({ id: request().id, ok: true, result: ["客户"] }) + "\n");
    const split = reply.indexOf(Buffer.from("客户")) + 1;
    child.stderr.write("private configuration");
    child.stdout.write(reply.subarray(0, split)); child.stdout.write(reply.subarray(split));
    assert.deepEqual(await result, ["客户"]); client.stop();
  });
  it("returns only validated engine codes, never arbitrary error text", async () => {
    const { child, client, request } = harness();
    const result = client.request("SIMULATE");
    child.stdout.write(JSON.stringify({ id: request().id, ok: false, error: { code: "password=private" } }) + "\n");
    await assert.rejects(result, { message: "MIGRATION_OPERATION_FAILED" }); client.stop();
  });
  it("fails all pending calls when an uncorrelated reply is received", async () => {
    const { child, client } = harness();
    const result = client.request("TABLES");
    child.stdout.write(JSON.stringify({ id: "unknown", ok: true, result: [] }) + "\n");
    await assert.rejects(result, { message: "MIGRATION_PROTOCOL_INVALID" }); assert.equal(client.closed, true);
  });
  it("does not report an import transport failure as a confirmed rollback", async () => {
    const { child, client } = harness();
    const result = client.request("IMPORT", { preparedToken: "prepared", confirm: true });
    child.emit("exit", 1);
    child.emit("close", 1);
    await assert.rejects(result, { message: "IMPORT_OUTCOME_UNKNOWN" });
  });
  it("ends stdin and awaits graceful engine cleanup without killing it", async () => {
    const { child, client, kills } = harness();
    let finished = false;
    const shutdown = client.closeGracefully();
    assert.equal(client.closeGracefully(), shutdown);
    void shutdown.then(() => { finished = true; });
    assert.equal(child.stdin.writableEnded, true);
    assert.equal(kills(), 0);
    await assert.rejects(client.request("TABLES"), { message: "MIGRATION_ENGINE_CLOSED" });
    await Promise.resolve();
    assert.equal(finished, false);
    child.emit("exit", 0); child.emit("close", 0);
    await shutdown;
    assert.equal(client.closed, true); assert.equal(kills(), 0);
  });
  it("drains a final import response after exit before closing the protocol", async () => {
    const { child, client, request, kills } = harness();
    const result = client.request("IMPORT", { preparedToken: "prepared", confirm: true });
    const shutdown = client.closeGracefully();
    child.emit("exit", 0);
    child.stdout.write(JSON.stringify({ id: request().id, ok: true, result: { completed: true } }) + "\n");
    child.emit("close", 0);
    assert.deepEqual(await result, { completed: true });
    await shutdown; assert.equal(kills(), 0);
  });
  it("bounds cleanup waiting and keeps a missing import outcome ambiguous", async () => {
    const { client, kills } = harness();
    const result = client.request("IMPORT", { preparedToken: "prepared", confirm: true });
    const rejected = assert.rejects(result, { message: "IMPORT_OUTCOME_UNKNOWN" });
    await client.closeGracefully(20);
    await rejected;
    assert.equal(kills(), 1); assert.equal(client.closed, true);
  });
});
