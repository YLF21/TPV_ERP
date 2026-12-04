const { spawn } = require("node:child_process");
const { randomUUID } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const ISO_COUNTRIES = new Set(require("../shared/iso-country-codes.json").split(" "));

const MAX_MESSAGE_BYTES = 32 * 1024 * 1024;
const MAX_PLAN_BYTES = 16 * 1024 * 1024;
const RENDERER_COMMANDS = new Set(["TABLES", "ROWS", "RESOLUTIONS", "PARTY_REVIEW", "SIMULATE"]);
const COMMAND_KEYS = {
  TABLES: [], RESOLUTIONS: ["plan"], PARTY_REVIEW: ["plan","page","size","validateMembers","targetDocumentNumber"],
  ROWS: ["table", "page", "size", "query", "sortBy", "direction", "filters", "plan", "sourceRowId"],
  SIMULATE: ["plan", "resolution"],
};
const plainObject = (value) => value !== null && typeof value === "object" && !Array.isArray(value);
const failure = (code) => Object.assign(new Error(code), { code });
const SOURCE_ONLY_TABLES = new Set(["country", "documentono", "hanzipinyin", "informeespecial", "inventariodocstock", "tablapropiedad"]);

function safeErrorCode(error) {
  return /^[A-Z][A-Z0-9_]{2,100}$/.test(error?.code ?? "") ? error.code : "MIGRATION_OPERATION_FAILED";
}

function validatePlanDocument(value) {
  if (!plainObject(value) || value.format !== "MIGRACION_DATOS_PLAN_V1"
      || Object.keys(value).some((key) => !["format", "plan", "resolution"].includes(key))) {
    throw failure("MIGRATION_PLAN_INVALID");
  }
  const plan = value.plan;
  if (!plainObject(plan) || plan.version !== 1 || !/^[a-f0-9]{64}$/i.test(plan.sourceSha256)
      || !Array.isArray(plan.rules) || plan.rules.length > 1000
      || Object.keys(plan).some((key) => !["version", "sourceSha256", "rules", "sourceOnlyTables", "sourceOnlyParties", "sourceOnlyTypoCustomers", "historyOnlyCustomers", "debtReconciliationEvidence", "partyReviews", "openPriceBootstrap", "conversions"].includes(key))) {
    throw failure("MIGRATION_PLAN_INVALID");
  }
  if (plan.conversions !== undefined && plan.conversions !== null) {
    const conversions = plan.conversions;
    if (!plainObject(conversions) || Object.keys(conversions).some((key) => key !== "customerDefaultCountry"))
      throw failure("MIGRATION_PLAN_INVALID");
    const country = conversions.customerDefaultCountry;
    if (country !== undefined && country !== null && country !== ""
        && (typeof country !== "string" || !ISO_COUNTRIES.has(country))) throw failure("MIGRATION_PLAN_INVALID");
  }
  if (plan.openPriceBootstrap !== undefined) {
    const item = plan.openPriceBootstrap;
    if (!plainObject(item) || Object.keys(item).length !== 4
        || Object.keys(item).some((key) => !["rowId", "sourceCode", "sourceName", "targetTaxPercent"].includes(key))
        || typeof item.rowId !== "string" || !/^articulo:[1-9][0-9]*$/.test(item.rowId) || item.sourceCode !== "0"
        || typeof item.sourceName !== "string" || !item.sourceName.trim() || item.sourceName !== item.sourceName.trim() || item.sourceName.length > 240
        || typeof item.targetTaxPercent !== "string"
        || !/^(?:0|[1-9]\d?|100)\.\d{2}$/.test(item.targetTaxPercent)
        || Number(item.targetTaxPercent) > 100) throw failure("MIGRATION_PLAN_INVALID");
  }
  if (plan.sourceOnlyTables !== undefined && (!Array.isArray(plan.sourceOnlyTables)
      || plan.sourceOnlyTables.length > SOURCE_ONLY_TABLES.size
      || plan.sourceOnlyTables.some((table) => typeof table !== "string" || !SOURCE_ONLY_TABLES.has(table))
      || new Set(plan.sourceOnlyTables).size !== plan.sourceOnlyTables.length)) {
    throw failure("MIGRATION_PLAN_INVALID");
  }
  if (plan.sourceOnlyParties !== undefined) {
    const selected = plan.sourceOnlyParties;
    if (!plainObject(selected) || Object.keys(selected).some((key) => !["cliente", "proveedor"].includes(key))
        || Object.keys(selected).length === 0 || Object.values(selected).some((ordinals) => !Array.isArray(ordinals)
          || ordinals.some((ordinal) => !Number.isSafeInteger(ordinal) || ordinal <= 0)
          || new Set(ordinals).size !== ordinals.length)) throw failure("MIGRATION_PLAN_INVALID");
  }
  const omittedRows = new Set();
  for (const ordinals of [plan.sourceOnlyTypoCustomers, plan.historyOnlyCustomers]) {
    if (ordinals === undefined) continue;
    if (!Array.isArray(ordinals) || ordinals.length > 100000) throw failure("MIGRATION_PLAN_INVALID");
    const legacyCustomers = new Set(plan.sourceOnlyParties?.cliente ?? []);
    for (const ordinal of ordinals) {
      const row = "cliente:" + ordinal;
      if (!Number.isSafeInteger(ordinal) || ordinal <= 0 || legacyCustomers.has(ordinal) || omittedRows.has(row)) throw failure("MIGRATION_PLAN_INVALID");
      omittedRows.add(row);
    }
  }
  const ids = new Set();
  const addressOmissions = new Set();
  if (plan.partyReviews !== undefined) {
    if (!Array.isArray(plan.partyReviews) || plan.partyReviews.length > 100000) throw failure("MIGRATION_PLAN_INVALID");
    const used = new Set();
    for (const d of plan.partyReviews) {
      if (!plainObject(d) || Object.keys(d).some(k => !["members","primary","legalName","documentType","documentNumber","mergeIntoExisting"].includes(k))
        || !Array.isArray(d.members) || !d.members.length || d.members.length > 500 || !d.members.includes(d.primary)
        || typeof d.primary !== "string" || typeof d.legalName !== "string" || !d.legalName.trim() || d.legalName.length > 255
        || typeof d.documentNumber !== "string" || !d.documentNumber.trim() || d.documentNumber.length > 64
        || !["DNI","NIF","CIF","NIE","PASAPORTE","OTRO"].includes(d.documentType)) throw failure("MIGRATION_PLAN_INVALID");
      if (Object.hasOwn(d,"mergeIntoExisting") && (d.mergeIntoExisting !== true || !d.primary.startsWith("cliente:") || d.members.length < 2)) throw failure("MIGRATION_PLAN_INVALID");
      for (const row of d.members) {
        if (typeof row !== "string" || !/^(cliente|proveedor):[1-9][0-9]*$/.test(row) || row.split(":")[0] !== d.primary.split(":")[0] || used.has(row) || omittedRows.has(row)) throw failure("MIGRATION_PLAN_INVALID");
        used.add(row);
      }
    }
  }
  if (plan.debtReconciliationEvidence !== undefined) {
    const d = plan.debtReconciliationEvidence;
    if (!plainObject(d) || Object.keys(d).length !== 2 || typeof d.json !== "string" || !d.json.length
      || Buffer.byteLength(d.json,"utf8") > 512*1024 || !/^[a-f0-9]{64}$/i.test(d.sha256 ?? "")
      || require("node:crypto").createHash("sha256").update(d.json,"utf8").digest("hex") !== d.sha256.toLowerCase())
      throw failure("MIGRATION_EVIDENCE_INVALID");
    let statement;
    try {statement=JSON.parse(d.json);} catch {throw failure("MIGRATION_EVIDENCE_INVALID");}
    if (statement?.format !== "MIGRACION_DATOS_DEBT_STATEMENT_V1" || statement.sourceSha256?.toUpperCase() !== plan.sourceSha256.toUpperCase()
      || !Array.isArray(statement.statements) || !statement.statements.length) throw failure("MIGRATION_EVIDENCE_INVALID");
  }
  for (const rule of plan.rules) {
    if (!plainObject(rule) || typeof rule.id !== "string" || !rule.id || ids.has(rule.id)
        || !["PRODUCT_IDENTIFIER", "POINTS_TO_LOYALTY", "FIELD_MAPPING", "COLUMN_MAPPING", "ADDRESS_FIELD_OMISSION", "UNIT_FACTOR", "DECIMAL_ROUNDING"].includes(rule.type)
        || typeof rule.table !== "string" || !/^[a-zA-Z0-9_]+$/.test(rule.table)) {
      throw failure("MIGRATION_PLAN_INVALID");
    }
    if (rule.type === "ADDRESS_FIELD_OMISSION") {
      const row = rule.selection?.rowIds?.[0];
      if (Object.keys(rule).some(k => !["id","type","table","sourceField","targetField","expectedValue","selection"].includes(k))
        || !["cliente","proveedor","clientesucursal","proveedorsucursal"].includes(rule.table)
        || !plainObject(rule.selection) || Object.keys(rule.selection).length !== 1
        || !Array.isArray(rule.selection.rowIds) || rule.selection.rowIds.length !== 1
        || typeof row !== "string" || !row.startsWith(rule.table + ":") || !/^[1-9][0-9]*$/.test(row.slice(rule.table.length + 1))
        || typeof rule.expectedValue !== "string" || !rule.expectedValue.trim() || rule.expectedValue.length > 65536
        || !(rule.targetField === "targetCountry" ? ["CountryID","Pais"].includes(rule.sourceField)
          : rule.targetField === "targetPostalCode" && rule.sourceField === "CodigoPostal")
        || addressOmissions.has(row + ":" + rule.targetField)) throw failure("MIGRATION_PLAN_INVALID");
      addressOmissions.add(row + ":" + rule.targetField);
    }
    ids.add(rule.id);
  }
  if (value.resolution !== null && (!plainObject(value.resolution)
      || value.resolution.sourceSha256 !== plan.sourceSha256)) {
    throw failure("MIGRATION_PLAN_INVALID");
  }
  if (Buffer.byteLength(JSON.stringify(value), "utf8") > MAX_PLAN_BYTES) throw failure("MIGRATION_PLAN_TOO_LARGE");
  return value;
}

function validateRendererCommand(command, args) {
  if (!RENDERER_COMMANDS.has(command) || !plainObject(args)
      || Object.keys(args).some((key) => !COMMAND_KEYS[command].includes(key))) {
    throw failure("MIGRATION_COMMAND_REJECTED");
  }
  if (Buffer.byteLength(JSON.stringify(args), "utf8") > MAX_PLAN_BYTES) throw failure("MIGRATION_PLAN_TOO_LARGE");
  if (command === "ROWS" && (typeof args.table !== "string" || !/^[a-zA-Z0-9_]+$/.test(args.table)
      || !Number.isInteger(args.page) || args.page < 0 || !Number.isInteger(args.size) || args.size < 1 || args.size > 200
      || (args.query !== undefined && (typeof args.query !== "string" || args.query.length > 1000))
      || (args.sourceRowId !== undefined && (typeof args.sourceRowId !== "string"
        || args.sourceRowId.length > 150 || !/^[a-zA-Z0-9_]+:[0-9]+$/.test(args.sourceRowId)
        || !args.sourceRowId.startsWith(args.table + ":")) )
      || (args.sortBy !== undefined && (typeof args.sortBy !== "string" || args.sortBy.length > 128))
      || (args.direction !== undefined && !["ASC", "DESC"].includes(args.direction)))) {
    throw failure("MIGRATION_COMMAND_REJECTED");
  }
  if (command === "PARTY_REVIEW" && ((args.page !== undefined && (!Number.isSafeInteger(args.page) || args.page < 0))
      || (args.size !== undefined && (!Number.isSafeInteger(args.size) || args.size < 1 || args.size > 200)))) throw failure("MIGRATION_COMMAND_REJECTED");
  if (command === "PARTY_REVIEW" && Object.hasOwn(args,"targetDocumentNumber")
      && (typeof args.targetDocumentNumber !== "string" || args.targetDocumentNumber.length > 64
        || !/^[A-Za-z0-9 .-]+$/.test(args.targetDocumentNumber) || !/[A-Za-z0-9]/.test(args.targetDocumentNumber)
        || ["validateMembers","page","size"].some(k=>Object.hasOwn(args,k)))) throw failure("MIGRATION_COMMAND_REJECTED");
  if (command === "PARTY_REVIEW" && args.validateMembers !== undefined && (!Array.isArray(args.validateMembers)
      || !args.validateMembers.length || args.validateMembers.length>500 || args.validateMembers.some(v=>typeof v!=="string"||!/^(cliente|proveedor):[1-9][0-9]{0,15}$/.test(v))
      || new Set(args.validateMembers).size!==args.validateMembers.length)) throw failure("MIGRATION_COMMAND_REJECTED");
  if (command === "SIMULATE" || command === "PARTY_REVIEW" || args.plan !== undefined) {
    validatePlanDocument({ format: "MIGRACION_DATOS_PLAN_V1", plan: args.plan, resolution: args.resolution ?? null });
  }
}

// Portable recipes contain schema identifiers only. Never serialize a plan, row selection or literal.
function sourceCoverageReport(source) {
  // Project schema metadata only; never export source row values, paths, store IDs, or session secrets.
  return {format:"MIGRACION_DATOS_COBERTURA_V1",schemaVersion:source.sourceSchemaVersion,tableCount:source.tableCount,
    indexedRows:source.totalRows,countedExcludedRows:source.countedExcludedRows,scannedRows:source.scannedRows,
    tables:source.tables.map(t=>({table:t.name,destination:t.destination,status:t.scopeStatus,reason:t.scopeReason,
      rows:t.rowCountKnown===false ? null : t.rowCount, columns:t.columns.map(c=>({field:c.name,disposition:c.disposition,
        masked:Boolean(c.masked),assignable:Boolean(c.mappingAllowed) && !c.masked && t.status==="AVAILABLE",targets:c.targetFields ?? []}))}))};
}
function validateMappingTemplate(value, source) {
  const bad = () => { throw failure("MIGRATION_TEMPLATE_INVALID"); };
  const exact = (object, keys) => plainObject(object) && Object.keys(object).length === keys.length
    && keys.every(key => Object.hasOwn(object, key));
  if (!exact(value, ["format", "schemaVersion", "columns"]) || value.format !== "MIGRACION_DATOS_COLUMNAS_V1"
      || typeof value.schemaVersion !== "string" || !/^\d{1,3}(\.\d{1,3}){1,2}$/.test(value.schemaVersion)
      || !Array.isArray(value.columns) || !value.columns.length || value.columns.length > 1000) bad();
  if (source && source.sourceSchemaVersion !== value.schemaVersion) bad();
  const owners = new Set(), inputs = new Set();
  for (const column of value.columns) {
    if (!exact(column, ["table", "sourceField", "targetField"])
        || !Object.values(column).every(key => typeof key === "string" && /^[A-Za-z][A-Za-z0-9_]{0,127}$/.test(key))) bad();
    const owner = column.table + ":" + column.targetField, input = column.table + ":" + column.sourceField;
    if (owners.has(owner) || inputs.has(input)) bad();
    owners.add(owner); inputs.add(input);
    if (source) {
      const table = source.tables.find(t => t.name === column.table && t.status === "AVAILABLE");
      if (!table?.columns.some(c => c.name === column.sourceField && c.mappingAllowed && !c.masked)
          || !table.mappingTargets?.some(t => t.field === column.targetField)) bad();
    }
  }
  return value;
}
function validateTargetArguments(args) {
  if (!plainObject(args) || Object.keys(args).some((key) => !["companyId", "storeId", "plan", "resolution"].includes(key))) {
    throw failure("MIGRATION_COMMAND_REJECTED");
  }
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
  if (!uuid.test(args.companyId ?? "") || !uuid.test(args.storeId ?? "")) throw failure("MIGRATION_TARGET_SCOPE_REQUIRED");
  validatePlanDocument({ format: "MIGRACION_DATOS_PLAN_V1", plan: args.plan, resolution: args.resolution ?? null });
}

function validateRecoveryArguments(args) {
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
  if (!plainObject(args) || Object.keys(args).some((key) => !["companyId", "storeId", "sourceSha256", "expectedPlanSha256", "expectedMigrationId"].includes(key))
      || !uuid.test(args.companyId ?? "") || !uuid.test(args.storeId ?? "")
      || !/^[a-f0-9]{64}$/i.test(args.sourceSha256 ?? "")) throw failure("MIGRATION_RECEIPT_SCOPE_REQUIRED");
  const result = { companyId: args.companyId, storeId: args.storeId, sourceSha256: args.sourceSha256 };
  if (args.expectedPlanSha256 !== undefined || args.expectedMigrationId !== undefined) {
    if (!/^[a-f0-9]{64}$/i.test(args.expectedPlanSha256 ?? "") || !uuid.test(args.expectedMigrationId ?? ""))
      throw failure("MIGRATION_RECEIPT_EXPECTATION_INVALID");
    result.expectedPlanSha256 = args.expectedPlanSha256; result.expectedMigrationId = args.expectedMigrationId;
  }
  return result;
}

function matchesPendingReceipt(ticket, receipt) {
  return Boolean(receipt?.completed === true && ticket?.expectedPlanSha256 && ticket?.expectedMigrationId
    && receipt.sourceSha256?.toUpperCase() === ticket.sourceSha256.toUpperCase()
    && receipt.planSha256?.toUpperCase() === ticket.expectedPlanSha256.toUpperCase()
    && receipt.migrationId?.toLowerCase() === ticket.expectedMigrationId.toLowerCase());
}

function aggregateReceiptReport(receipt, locale = "es") {
  if (receipt?.completed !== true || receipt.reconciliation?.estado !== "COMPLETADA"
      || !Array.isArray(receipt.reconciliation.reconciliaciones)) throw failure("MIGRATION_RECEIPT_UNAVAILABLE");
  const safeCode = (value) => typeof value === "string" && /^[A-Z][A-Z0-9_]{0,100}$/.test(value) ? value : null;
  const safeHash = (value) => typeof value === "string" && /^[a-f0-9]{64}$/i.test(value) ? value : null;
  const safeNumber = (value) => Number.isSafeInteger(value) && value >= 0 ? value : null;
  const safeDecimal = (value) => typeof value === "string" && /^-?[0-9]{1,100}(\.[0-9]{1,100})?$/.test(value) ? value : null;
  const checklistText = {
    es: ["Conserve el plan y el backup técnico en una ubicación protegida.", "Cierre el migrador y reinicie el backend mediante el procedimiento habitual.",
      "Compruebe productos, existencias, clientes, proveedores, histórico, vales y deudas en el ERP. No genere cobros reales para probar.",
      "Si se importó fidelización, complete el bootstrap y la sincronización oficial antes de descontar compras. No añada otra vez el saldo como ajuste.",
      "La carga confirmada no acredita que la puesta en marcha haya terminado. No repita la importación."],
    en: ["Keep the plan and technician backup in a protected location.", "Close the migration tool and restart the backend using the normal procedure.",
      "Check products, stock, customers, suppliers, history, vouchers and debts in the ERP. Do not create real payments for testing.",
      "If loyalty was imported, complete official bootstrap and synchronization before spending balances. Do not add the balance again as an adjustment.",
      "Confirmed loading does not prove setup completion. Do not repeat the import."],
    zh: ["将方案和技术备份保存在受保护的位置。", "关闭迁移工具并按正常流程重启后端。", "在 ERP 中核对商品、库存、客户、供应商、历史单据、代金券和欠款。不要为测试生成真实收付款。",
      "如已导入会员余额，抵扣购物前请完成官方初始化与同步。不要再次调整添加余额。", "数据载入确认不表示门店启用流程已完成。不要重复导入。"],
  };
  return { format: "MIGRATION_AGGREGATE_RECEIPT_V1", status: "CONFIRMED", retryAllowed: false, checklistText: checklistText[locale] ?? checklistText.es,
    migrationId: /^[0-9a-f-]{36}$/i.test(receipt.migrationId ?? "") ? receipt.migrationId : null,
    sourceSha256: safeHash(receipt.sourceSha256), planSha256: safeHash(receipt.planSha256),
    backupToken: /^[a-f0-9]{32}$/i.test(receipt.backupToken ?? "") ? receipt.backupToken : null,
    finalizedAt: /^\d{4}-\d{2}-\d{2}T[0-9:.]+Z$/.test(receipt.reconciliation.finalizadoEn ?? "") ? receipt.reconciliation.finalizadoEn : null,
    reconciliation: receipt.reconciliation.reconciliaciones.map((row) => ({ scope: safeCode(row.ambito),
      sourceCount: safeNumber(row.registrosOrigen), importedCount: safeNumber(row.registrosImportados), omittedCount: safeNumber(row.registrosOmitidos),
      sourceTotal: safeDecimal(row.totalOrigen), importedTotal: safeDecimal(row.totalImportado), omissionReason: safeCode(row.resultadoCodigo) })),
    checklist: ["KEEP_PLAN_AND_TECHNICIAN_BACKUP", "CLOSE_MIGRATION_TOOL", "RESTART_BACKEND_USING_NORMAL_PROCEDURE",
      "CHECK_PRODUCTS_STOCK_PARTIES_HISTORY_VOUCHERS_DEBTS", "DO_NOT_CREATE_REAL_PAYMENTS_FOR_TESTING",
      "COMPLETE_OFFICIAL_LOYALTY_BOOTSTRAP_AND_SYNC_IF_IMPORTED", "DO_NOT_ADD_IMPORTED_BALANCE_AGAIN", "DO_NOT_REPEAT_IMPORT"] };
}

function childEnvironment(environment = process.env) {
  const keys = ["SYSTEMROOT", "WINDIR", "TEMP", "TMP", "LANG", "LC_ALL", "PATH", "JAVA_HOME",
    "TPV_DB_URL", "TPV_DB_USERNAME", "TPV_DB_PASSWORD", "TPV_MIGRATION_LOCK_DIRECTORY",
    "TPV_MIGRATION_RESOLUTION_KEY", "TPV_PG_DUMP_COMMAND", "TPV_PG_RESTORE_COMMAND", "TPV_PG_COMMAND_TIMEOUT"];
  return Object.fromEntries(Object.entries(environment).filter(([key]) => keys.includes(key.toUpperCase())));
}

function requireRegularFile(value) {
  if (typeof value !== "string" || !path.isAbsolute(value)) throw failure("MIGRATION_RUNTIME_UNAVAILABLE");
  const stat = fs.lstatSync(value);
  if (!stat.isFile() || stat.isSymbolicLink()) throw failure("MIGRATION_RUNTIME_UNAVAILABLE");
  return value;
}

class MigrationProtocolClient {
  constructor({ java, jar, cwd, environment, spawnProcess = spawn, timeoutMs = 30 * 60 * 1000 }) {
    this.pending = new Map();
    this.buffer = Buffer.alloc(0);
    this.closed = false;
    this.closing = false;
    this.exited = false;
    this.timeoutMs = timeoutMs;
    this.child = spawnProcess(java, ["-jar", jar, "escritorio"], {
      cwd, windowsHide: true, shell: false, stdio: ["pipe", "pipe", "pipe"], env: childEnvironment(environment),
    });
    this.child.stdout.on("data", (chunk) => this.consume(chunk));
    // Diagnostic output may contain local configuration. Drain it without forwarding it.
    this.child.stderr.on("data", () => {});
    this.child.on("error", () => this.stop("MIGRATION_ENGINE_UNAVAILABLE"));
    this.child.on("exit", () => { this.exited = true; });
    // Wait for drained stdout as well, so a final IMPORT reply is not lost on exit.
    this.child.on("close", () => this.finish("MIGRATION_ENGINE_CLOSED"));
    this.child.stdin.on("error", () => this.stop("MIGRATION_ENGINE_CLOSED"));
  }

  request(command, args = {}) {
    if (this.closed || this.closing) return Promise.reject(failure("MIGRATION_ENGINE_CLOSED"));
    const id = randomUUID();
    const line = JSON.stringify({ id, command, args }) + "\n";
    if (Buffer.byteLength(line, "utf8") > MAX_MESSAGE_BYTES) return Promise.reject(failure("MIGRATION_MESSAGE_TOO_LARGE"));
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => this.stop("MIGRATION_ENGINE_TIMEOUT"), this.timeoutMs);
      timer.unref?.();
      this.pending.set(id, { resolve, reject, timer, command });
      this.child.stdin.write(line, (error) => { if (error) this.stop("MIGRATION_ENGINE_CLOSED"); });
    });
  }

  consume(chunk) {
    if (this.closed) return;
    this.buffer = Buffer.concat([this.buffer, Buffer.from(chunk)]);
    let newline;
    while ((newline = this.buffer.indexOf(10)) >= 0) {
      if (newline > MAX_MESSAGE_BYTES) return this.stop("MIGRATION_MESSAGE_TOO_LARGE");
      const line = this.buffer.subarray(0, newline).toString("utf8").trim();
      this.buffer = this.buffer.subarray(newline + 1);
      if (!line) continue;
      let message;
      try { message = JSON.parse(line); } catch { return this.stop("MIGRATION_PROTOCOL_INVALID"); }
      const pending = this.pending.get(message.id);
      if (!pending || typeof message.ok !== "boolean") return this.stop("MIGRATION_PROTOCOL_INVALID");
      clearTimeout(pending.timer);
      this.pending.delete(message.id);
      if (message.ok) pending.resolve(message.result);
      else pending.reject(failure(safeErrorCode(message.error)));
    }
    if (this.buffer.length > MAX_MESSAGE_BYTES) this.stop("MIGRATION_MESSAGE_TOO_LARGE");
  }

  closeGracefully(timeoutMs = 5000) {
    if (this.shutdownPromise) return this.shutdownPromise;
    if (this.closed) return Promise.resolve();
    this.closing = true;
    this.shutdownPromise = new Promise((resolve) => { this.resolveShutdown = resolve; });
    this.shutdownTimer = setTimeout(() => this.stop("MIGRATION_ENGINE_CLOSE_TIMEOUT"), timeoutMs);
    // EOF lets Java release its destination lease and delete the local session cache.
    // Continue consuming responses already in flight until its pipes have closed.
    this.child.stdin.end();
    return this.shutdownPromise;
  }

  finish(code) {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.shutdownTimer);
    for (const { reject, timer, command } of this.pending.values()) {
      clearTimeout(timer);
      reject(failure(command === "IMPORT" ? "IMPORT_OUTCOME_UNKNOWN" : code));
    }
    this.pending.clear();
    this.buffer = Buffer.alloc(0);
    this.resolveShutdown?.();
  }

  stop(code = "MIGRATION_ENGINE_CLOSED") {
    if (this.closed) return;
    this.finish(code);
    this.child.stdin.destroy();
    if (!this.exited) this.child.kill();
  }
}

function assertTrustedSender(event, window, expectedUrl) {
  if (!window || window.isDestroyed() || event.sender !== window.webContents
      || event.senderFrame !== window.webContents.mainFrame) throw failure("MIGRATION_SENDER_REJECTED");
  let actual;
  try { actual = new URL(event.senderFrame.url); } catch { throw failure("MIGRATION_SENDER_REJECTED"); }
  actual.hash = "";
  actual.search = "";
  if (actual.href !== expectedUrl) throw failure("MIGRATION_SENDER_REJECTED");
}

module.exports = { MigrationProtocolClient, sourceCoverageReport, validateMappingTemplate, validatePlanDocument, validateRendererCommand, validateTargetArguments, assertTrustedSender,
  childEnvironment, requireRegularFile, safeErrorCode, failure, MAX_PLAN_BYTES, validateRecoveryArguments, aggregateReceiptReport, matchesPendingReceipt };
