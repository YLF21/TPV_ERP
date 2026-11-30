const { app, BrowserWindow, dialog, ipcMain, session } = require("electron");
const { isDeepStrictEqual } = require("node:util");
const fs = require("node:fs/promises");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { validateRecoveryArguments, aggregateReceiptReport, matchesPendingReceipt } = require("./migration-protocol.cjs");
const { configureMigrationProfile } = require("./migration-profile.cjs");
const { MigrationProtocolClient, validatePlanDocument, validateRendererCommand, validateTargetArguments, assertTrustedSender,
  requireRegularFile, safeErrorCode, failure, MAX_PLAN_BYTES } = require("./migration-protocol.cjs");

let window;
let client;
let sourceSha256;
let sourceInventory;
let dirty = false;
let closing = false;
let expectedUrl;
let locale = "es";
let prepared;
let recoveryTicket;
let recoveryReviewed = false;
let lastReceipt;
const recoveryPath = () => path.join(app.getPath("userData"), "migration-pending-receipt.json");
async function clearRecoveryTicket() {
  await fs.unlink(recoveryPath());
  recoveryTicket = undefined;
}
let targetOperation = false;
let quitting = false;
let quitReady = false;
let closePromptPending = false;
const text = {
  es: { title: "Migración de datos", open: "Abrir copia local", plan: "Abrir plan de migración", save: "Guardar plan de migración",
    unsaved: "Hay cambios sin guardar. ¿Desea descartarlos?", discard: "Descartar cambios", cancel: "Cancelar", exists: "El archivo ya existe. Elija otro nombre para conservar ambas versiones.",
    backup: "Carpeta técnica de copias de seguridad", confirmImport: "¿Importar el plan preparado en esta instalación?", import: "Importar datos", company: "Empresa", store: "Tienda", records: "Registros", changes: "Con cambios", closePrepared: "La preparación está bloqueando el destino. ¿Liberarla y cerrar?", release: "Liberar y cerrar" },
  en: { title: "Data migration", open: "Open local backup", plan: "Open migration plan", save: "Save migration plan",
    unsaved: "There are unsaved changes. Discard them?", discard: "Discard changes", cancel: "Cancel", exists: "The file already exists. Choose another name to keep both versions.",
    backup: "Technician safety backup folder", confirmImport: "Import the prepared plan into this installation?", import: "Import data", company: "Company", store: "Store", records: "Records", changes: "Changed", closePrepared: "Preparation is locking the destination. Release it and close?", release: "Release and close" },
  zh: { title: "数据迁移", open: "打开本地备份", plan: "打开迁移方案", save: "保存迁移方案",
    unsaved: "存在未保存的更改。是否放弃？", discard: "放弃更改", cancel: "取消", exists: "文件已存在。请选择新名称以保留两个版本。",
    backup: "技术安全备份文件夹", confirmImport: "是否将已准备的方案导入此安装？", import: "导入数据", company: "公司", store: "门店", records: "记录", changes: "更改", closePrepared: "准备状态正在锁定目标。是否释放并关闭？", release: "释放并关闭" },
};
const label = () => text[locale];
const destinationLabels = () => ({ es: ["Base de datos", "Esquema"], en: ["Database", "Schema"], zh: ["数据库", "数据库模式"] })[locale];
const receiptExportLabel = () => ({ es: "Guardar informe agregado y checklist", en: "Save aggregate report and checklist", zh: "保存汇总报告和检查清单" })[locale];

function engine() {
  if (quitting) throw failure("MIGRATION_ENGINE_CLOSED");
  if (client?.closed) client = undefined;
  if (!client) {
    const java = app.isPackaged
      ? path.join(process.resourcesPath, "runtime", "bin", process.platform === "win32" ? "java.exe" : "java")
      : process.env.TPV_MIGRATION_JAVA || path.join(process.env.JAVA_HOME || "", "bin", process.platform === "win32" ? "java.exe" : "java");
    const jar = app.isPackaged ? path.join(process.resourcesPath, "engine", "migracion-datos.jar")
      : path.resolve(__dirname, "../../tools/data-migrator/target/migracion-datos.jar");
    try { requireRegularFile(java); requireRegularFile(jar); }
    catch { throw failure("MIGRATION_RUNTIME_UNAVAILABLE"); }
    const { TPV_MIGRATION_PROFILE_DIRECTORY: _profileDirectory, ...engineEnvironment } = process.env;
    client = new MigrationProtocolClient({ java, jar, cwd: path.dirname(jar), environment: engineEnvironment });
  }
  return client;
}

async function confirmDiscard() {
  if (!dirty) return true;
  const answer = await dialog.showMessageBox(window, { type: "question", title: label().title, message: label().unsaved,
    buttons: [label().cancel, label().discard], defaultId: 0, cancelId: 0, noLink: true });
  return answer.response === 1;
}

function handle(channel, action) {
  ipcMain.handle(channel, async (event, ...args) => {
    try {
      assertTrustedSender(event, window, expectedUrl);
      if (quitting) throw failure("MIGRATION_ENGINE_CLOSED");
      return await action(...args);
    }
    catch (error) { throw new Error(safeErrorCode(error)); }
  });
}

function registerIpc() {
  handle("migration:open-source", async () => {
    if (!(await confirmDiscard())) return null;
    const selected = await dialog.showOpenDialog(window, { title: label().open, properties: ["openFile"],
      filters: [{ name: label().open, extensions: ["bhb", "7z"] }, { name: "*", extensions: ["*"] }] });
    if (selected.canceled || selected.filePaths.length !== 1) return null;
    const source = selected.filePaths[0];
    const stat = await fs.lstat(source);
    if (!stat.isFile() || stat.isSymbolicLink()) throw failure("MIGRATION_SOURCE_INVALID");
    const result = await engine().request("OPEN", { source });
    sourceSha256 = result.sourceSha256;
    lastReceipt = undefined;
    sourceInventory = result;
    prepared = undefined;
    dirty = false;
    return result;
  });
  handle("migration:command", async (command, args) => {
    validateRendererCommand(command, args);
    if (!sourceSha256) throw failure("MIGRATION_SOURCE_REQUIRED");
    if (args.plan && args.plan.sourceSha256 !== sourceSha256) throw failure("MIGRATION_SOURCE_MISMATCH");
    if (command === "SIMULATE" || (command === "PARTY_REVIEW"
        && (args.validateMembers || (prepared && !isDeepStrictEqual(args.plan, prepared.plan))))) prepared = undefined;
    return engine().request(command, args);
  });
  async function targetAction(args, action) {
    if (targetOperation) throw failure("MIGRATION_OPERATION_IN_PROGRESS");
    if (recoveryTicket || recoveryReviewed) throw failure("IMPORT_OUTCOME_UNKNOWN");
    validateTargetArguments(args);
    if (!sourceSha256 || args.plan.sourceSha256 !== sourceSha256) throw failure("MIGRATION_SOURCE_MISMATCH");
    targetOperation = true;
    try { lastReceipt = undefined; return await action(); } finally { targetOperation = false; }
  }
  handle("migration:check-target", (args) => targetAction(args, async () => {
    prepared = undefined;
    return engine().request("CHECK_TARGET", args);
  }));
  handle("migration:prepare-target", (args) => targetAction(args, async () => {
    const selected = await dialog.showOpenDialog(window, { title: label().backup, properties: ["openDirectory"] });
    if (selected.canceled || selected.filePaths.length !== 1) return null;
    const result = await engine().request("PREPARE", { ...args, backupDirectory: selected.filePaths[0] });
    prepared = result.accepted && result.preparedToken ? { token: result.preparedToken, plan: args.plan, companyId: args.companyId,
      storeId: args.storeId, sourceSha256, counts: result.simulation?.counts, target: result.target, expiresAt: result.expiresAt,
      expectedReceipt: result.expectedReceipt, schemaVersion: result.preflight?.actualSchemaVersion } : undefined;
    const { preparedToken: _token, ...safe } = result;
    return safe;
  }));
  handle("migration:import-prepared", async () => {
    if (targetOperation) throw failure("MIGRATION_OPERATION_IN_PROGRESS");
    if (!prepared) throw failure("MIGRATION_PREPARATION_REQUIRED");
    if (recoveryTicket) throw failure("IMPORT_OUTCOME_UNKNOWN");
    targetOperation = true;
    try {
      const frozen = prepared;
      if (!Number.isFinite(Date.parse(frozen.expiresAt)) || Date.now() >= Date.parse(frozen.expiresAt)) {
        prepared = undefined; throw failure("PREPARATION_EXPIRED");
      }
      if (!frozen.target?.companyName || !frozen.target?.database || !frozen.target?.schema || !Number.isInteger(frozen.schemaVersion)) throw failure("TARGET_IDENTITY_UNVERIFIABLE");
      const answer = await dialog.showMessageBox(window, { type: "warning", title: label().title, message: label().confirmImport,
        detail: `${label().company}: ${frozen.target.companyName} (${frozen.companyId})\n${label().store}: ${frozen.target.storeName || "—"} (${frozen.storeId})\n${destinationLabels()[0]}: ${frozen.target.database}\n${destinationLabels()[1]}: ${frozen.target.schema} · V${frozen.schemaVersion}\n${label().records}: ${frozen.counts?.rows ?? "—"}\n${label().changes}: ${frozen.counts?.changed ?? "—"}\nSHA-256: ${frozen.sourceSha256}`,
        buttons: [label().cancel, label().import], defaultId: 0, cancelId: 0, noLink: true });
      if (answer.response !== 1) return null;
      try {
        if (Date.now() >= Date.parse(frozen.expiresAt)) throw failure("PREPARATION_EXPIRED");
        if (!frozen.expectedReceipt?.migrationId || !frozen.expectedReceipt?.planSha256) throw failure("MIGRATION_RECEIPT_EXPECTATION_INVALID");
        recoveryTicket = validateRecoveryArguments({ companyId: frozen.companyId, storeId: frozen.storeId, sourceSha256: frozen.sourceSha256,
          expectedMigrationId: frozen.expectedReceipt.migrationId, expectedPlanSha256: frozen.expectedReceipt.planSha256 });
        // Persist the receipt lookup scope before sending IMPORT. A crash cannot silently enable another attempt.
        const ticketFile = await fs.open(recoveryPath(), "wx", 0o600);
        try { await ticketFile.writeFile(JSON.stringify(recoveryTicket), "utf8"); await ticketFile.sync(); }
        finally { await ticketFile.close(); }
        const result = await engine().request("IMPORT", { preparedToken: frozen.token, confirm: true });
        if (!matchesPendingReceipt(recoveryTicket,result)) throw failure("IMPORT_OUTCOME_UNKNOWN");
        lastReceipt = result; dirty = false;
        try { await clearRecoveryTicket(); } catch { /* Keep the recovery lock until a verified lookup succeeds. */ }
        return result;
      } catch (error) {
        if (safeErrorCode(error) === "IMPORT_ROLLED_BACK" && recoveryTicket) {
          try { await clearRecoveryTicket(); } catch {}
        }
        throw error;
      } finally { prepared = undefined; }
    } finally { targetOperation = false; }
  });
  handle("migration:cancel-prepared", async () => {
    if (targetOperation) throw failure("MIGRATION_OPERATION_IN_PROGRESS");
    prepared = undefined;
    await engine().request("CANCEL");
  });
  handle("migration:recovery-context", async () => recoveryTicket ?? null);
  handle("migration:recover-receipt", async (args) => {
    if (targetOperation || prepared) throw failure("MIGRATION_OPERATION_IN_PROGRESS");
    const scope = validateRecoveryArguments(args);
    if (recoveryTicket && (scope.companyId !== recoveryTicket.companyId || scope.storeId !== recoveryTicket.storeId
        || scope.sourceSha256.toUpperCase() !== recoveryTicket.sourceSha256.toUpperCase())) throw failure("MIGRATION_SOURCE_MISMATCH");
    targetOperation = true;
    try {
      recoveryReviewed = true;
      lastReceipt = undefined;
      const result = await engine().request("RECOVER_RECEIPT", recoveryTicket ?? scope);
      if (result.status === "CONFIRMED" && result.receipt?.completed === true) {
        if (recoveryTicket && !matchesPendingReceipt(recoveryTicket,result.receipt)) return { status: "UNVERIFIABLE", retryAllowed: false };
        lastReceipt = result.receipt;
        if (recoveryTicket) { try { await clearRecoveryTicket(); } catch {} }
      }
      return result;
    } finally { targetOperation = false; }
  });
  handle("migration:save-receipt", async () => {
    const report = aggregateReceiptReport(lastReceipt, locale);
    const selected = await dialog.showSaveDialog(window, { title: receiptExportLabel(), defaultPath: "migration-aggregate-receipt.json",
      filters: [{ name: "JSON", extensions: ["json"] }] });
    if (selected.canceled || !selected.filePath) return false;
    if (path.extname(selected.filePath).toLowerCase() !== ".json") throw failure("MIGRATION_REPORT_PATH_INVALID");
    let file;
    try { file = await fs.open(selected.filePath, "wx", 0o600); }
    catch (error) { if (error.code === "EEXIST") return false; throw failure("MIGRATION_REPORT_SAVE_FAILED"); }
    try { await file.writeFile(JSON.stringify(report,null,2)+"\n","utf8"); await file.sync(); }
    finally { await file.close(); }
    return true;
  });
  handle("migration:confirm-discard", confirmDiscard);
  handle("migration:load-plan", async () => {
    if (!sourceSha256) throw failure("MIGRATION_SOURCE_REQUIRED");
    if (!(await confirmDiscard())) return null;
    const selected = await dialog.showOpenDialog(window, { title: label().plan, properties: ["openFile"],
      filters: [{ name: label().plan, extensions: ["json"] }] });
    if (selected.canceled || selected.filePaths.length !== 1) return null;
    const target = selected.filePaths[0];
    const before = await fs.lstat(target);
    if (!before.isFile() || before.isSymbolicLink() || before.size > MAX_PLAN_BYTES) throw failure("MIGRATION_PLAN_INVALID");
    const file = await fs.open(target, "r");
    let value;
    try {
      const stat = await file.stat();
      if (!stat.isFile() || stat.dev !== before.dev || stat.ino !== before.ino || stat.size > MAX_PLAN_BYTES) throw failure("MIGRATION_PLAN_INVALID");
      value = validatePlanDocument(JSON.parse(await file.readFile("utf8")));
    } finally { await file.close(); }
    if (value.plan.sourceSha256 !== sourceSha256) throw failure("MIGRATION_SOURCE_MISMATCH");
    dirty = false;
    return value;
  });
  handle("migration:save-plan", async (supplied) => {
    const value = validatePlanDocument(supplied);
    if (!sourceSha256 || value.plan.sourceSha256 !== sourceSha256) throw failure("MIGRATION_SOURCE_MISMATCH");
    const selected = await dialog.showSaveDialog(window, { title: label().save, defaultPath: "migracion-datos-plan.json",
      filters: [{ name: label().save, extensions: ["json"] }], properties: ["showOverwriteConfirmation"] });
    if (selected.canceled || !selected.filePath) return false;
    let file;
    try { file = await fs.open(selected.filePath, "wx", 0o600); }
    catch (error) {
      if (error.code === "EEXIST") {
        await dialog.showMessageBox(window, { type: "info", title: label().title, message: label().exists });
        return false;
      }
      throw failure("MIGRATION_PLAN_SAVE_FAILED");
    }
    try { await file.writeFile(JSON.stringify(value, null, 2) + "\n", "utf8"); await file.sync(); }
    catch { throw failure("MIGRATION_PLAN_SAVE_FAILED"); }
    finally { await file.close(); }
    dirty = false;
    return true;
  });
  const templateTitle = () => ({ es: "Plantilla de columnas", en: "Column template", zh: "列映射模板" })[locale];
  handle("migration:save-coverage",async () => {
    if (!sourceInventory || targetOperation) throw failure("MIGRATION_COMMAND_REJECTED");
    const report = require("./migration-protocol.cjs").sourceCoverageReport(sourceInventory);
    const selected = await dialog.showSaveDialog(window,{title:({es:"Matriz de cobertura",en:"Coverage matrix",zh:"覆盖范围表"})[locale],
      defaultPath:"migracion-cobertura.json",filters:[{name:"JSON",extensions:["json"]}]});
    if(selected.canceled || !selected.filePath) return false;
    if(path.extname(selected.filePath).toLowerCase()!==".json") throw failure("MIGRATION_REPORT_PATH_INVALID");
    const file=await fs.open(selected.filePath,"wx",0o600);
    try{await file.writeFile(JSON.stringify(report,null,2)+"\n","utf8");await file.sync();}finally{await file.close();}
    return true;
  });
  handle("migration:load-template", async () => {
    if (!sourceInventory || targetOperation || prepared) throw failure("MIGRATION_COMMAND_REJECTED");
    const selected = await dialog.showOpenDialog(window, { title: templateTitle(), properties: ["openFile"],
      filters: [{ name: templateTitle(), extensions: ["json"] }] });
    if (selected.canceled || selected.filePaths.length !== 1) return null;
    const filePath = selected.filePaths[0], stat = await fs.lstat(filePath);
    if (!stat.isFile() || stat.isSymbolicLink() || stat.size > 512 * 1024) throw failure("MIGRATION_TEMPLATE_INVALID");
    const file = await fs.open(filePath, "r");
    try {
      const opened = await file.stat();
      if (!opened.isFile() || opened.dev !== stat.dev || opened.ino !== stat.ino || opened.size > 512 * 1024) throw failure("MIGRATION_TEMPLATE_INVALID");
      const data = Buffer.alloc(512 * 1024 + 1);
      const { bytesRead } = await file.read(data, 0, data.length, 0);
      if (bytesRead !== opened.size || bytesRead >= data.length) throw failure("MIGRATION_TEMPLATE_INVALID");
      return require("./migration-protocol.cjs").validateMappingTemplate(JSON.parse(data.toString("utf8", 0, bytesRead)));
    } catch { throw failure("MIGRATION_TEMPLATE_INVALID"); } finally { await file.close(); }
  });
  handle("migration:save-template", async (value) => {
    if (!sourceInventory || targetOperation || prepared) throw failure("MIGRATION_COMMAND_REJECTED");
    require("./migration-protocol.cjs").validateMappingTemplate(value, sourceInventory);
    const selected = await dialog.showSaveDialog(window, { title: templateTitle(), defaultPath: "migracion-columnas.json",
      filters: [{ name: templateTitle(), extensions: ["json"] }] });
    if (selected.canceled || !selected.filePath) return false;
    if (path.extname(selected.filePath).toLowerCase() !== ".json") throw failure("MIGRATION_TEMPLATE_SAVE_FAILED");
    const file = await fs.open(selected.filePath, "wx", 0o600).catch(() => { throw failure("MIGRATION_TEMPLATE_SAVE_FAILED"); });
    try { await file.writeFile(JSON.stringify(value, null, 2) + "\n", "utf8"); await file.sync(); } finally { await file.close(); }
    return true;
  });
  ipcMain.on("migration:dirty", (event, value) => {
    try { assertTrustedSender(event, window, expectedUrl); if (typeof value === "boolean") dirty = value; } catch {}
  });
  ipcMain.on("migration:locale", (event, value) => {
    try { assertTrustedSender(event, window, expectedUrl); if (["es", "en", "zh"].includes(value)) { locale = value; window.setTitle(label().title); } } catch {}
  });
}

configureMigrationProfile(app, process.env.TPV_MIGRATION_PROFILE_DIRECTORY);
if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.whenReady().then(async () => {
    try {
      const pending = await fs.lstat(recoveryPath());
      if (!pending.isFile() || pending.isSymbolicLink() || pending.size > 2048) throw failure("MIGRATION_RECOVERY_STATE_INVALID");
      const file = await fs.open(recoveryPath(), "r");
      try {
        const opened = await file.stat();
        if (!opened.isFile() || opened.dev !== pending.dev || opened.ino !== pending.ino || opened.size > 2048) throw failure("MIGRATION_RECOVERY_STATE_INVALID");
        recoveryTicket = validateRecoveryArguments(JSON.parse(await file.readFile("utf8")));
      } finally { await file.close(); }
    } catch (error) { if (error.code !== "ENOENT") throw error; }
    const partition = session.fromPartition("migration-technician");
    partition.setPermissionRequestHandler((_webContents, _permission, callback) => callback(false));
    partition.setPermissionCheckHandler(() => false);
    partition.on("will-download", (event) => event.preventDefault());
    const page = pathToFileURL(path.resolve(__dirname, "../apps/app-migration/dist/index.html")).href;
    expectedUrl = page;
    window = new BrowserWindow({ title: label().title, width: 1480, height: 960, minWidth: 900, minHeight: 600,
      backgroundColor: "#eef1f5", show: false, autoHideMenuBar: true,
      webPreferences: { preload: path.join(__dirname, "migration-preload.cjs"), nodeIntegration: false,
        contextIsolation: true, sandbox: true, webSecurity: true, allowRunningInsecureContent: false,
        webviewTag: false, devTools: !app.isPackaged, session: partition } });
    window.removeMenu();
    window.webContents.setWindowOpenHandler(() => ({ action: "deny" }));
    window.webContents.on("will-navigate", (event) => event.preventDefault());
    window.webContents.on("will-attach-webview", (event) => event.preventDefault());
    window.on("close", (event) => {
      if (targetOperation) { event.preventDefault(); return; }
      if (closing || (!dirty && !prepared)) return;
      event.preventDefault();
      if (closePromptPending) return;
      closePromptPending = true;
      void (async () => {
        if (!(await confirmDiscard())) return;
        if (prepared) {
          const answer = await dialog.showMessageBox(window, { type: "question", title: label().title, message: label().closePrepared,
            buttons: [label().cancel, label().release], defaultId: 0, cancelId: 0, noLink: true });
          if (answer.response !== 1) return;
          try { await engine().request("CANCEL"); } catch {}
          prepared = undefined;
        }
        closing = true; window.close();
      })().finally(() => { closePromptPending = false; });
    });
    window.once("ready-to-show", () => window.show());
    registerIpc();
    await window.loadURL(page);
  }).catch(() => { app.exit(1); });
  app.on("second-instance", () => { if (window) { if (window.isMinimized()) window.restore(); window.focus(); } });
  app.on("window-all-closed", () => app.quit());
  app.on("before-quit", (event) => {
    if (quitReady) return;
    if (targetOperation) { event.preventDefault(); return; }
    // Do not end a usable engine if the technician cancels the close dialog.
    if (window && !window.isDestroyed() && !closing && (dirty || prepared)) {
      event.preventDefault(); window.close(); return;
    }
    if (!client) return;
    event.preventDefault();
    if (quitting) return;
    quitting = true;
    void client.closeGracefully().finally(() => { quitReady = true; app.quit(); });
  });
}
