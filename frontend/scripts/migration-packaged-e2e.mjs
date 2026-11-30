import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { _electron as electron, expect as playwrightExpect } from "@playwright/test";

const expect = playwrightExpect.configure({ timeout: 60_000 });

// Called by DesktopPackagedElectronPostgreSqlTest, which alone owns the two disposable databases.
// Native dialogs are automated in the main process. Every renderer action uses the actual UI;
// source loading, simulation, preflight, backup and import use real IPC and the packaged Java engine.
assert.equal(process.env.TPV_MIGRATION_PACKAGED_E2E, "1", "Explicit disposable-database opt-in required");
assert.match(process.env.TPV_DB_URL ?? "", /^jdbc:postgresql:\/\/(?:localhost|127\.0\.0\.1|\[::1\]):\d{1,5}\/migrator_fresh_test_[a-f0-9]{32}_source$/);
const config = JSON.parse(fs.readFileSync(process.argv[2], "utf8"));
const phase = process.argv[3];
assert.ok(["rollback", "lost-reply", "recover", "receipt-150"].includes(phase));
const deviceScale = ["lost-reply", "receipt-150"].includes(phase) ? 1.5 : 1.25;
const hash = (file) => crypto.createHash("sha256").update(fs.readFileSync(file)).digest("hex");
const asar = path.join(path.dirname(config.executable), "resources", "app.asar");
const packageHash = hash(asar);
const engineHash = hash(path.join(path.dirname(config.executable), "resources", "engine", "migracion-datos.jar"));
assert.equal(engineHash, hash(path.resolve("../tools/data-migrator/target/migracion-datos.jar")), "Rebuild the package: bundled engine differs from the current built JAR");
const environment = { ...process.env };
delete environment.ELECTRON_RUN_AS_NODE;
const app = await electron.launch({ executablePath: config.executable,
  args: [`--force-device-scale-factor=${deviceScale}`], env: environment, timeout: 60_000 });
let page;
try {
  assert.equal(await app.evaluate(({ app }) => app.isPackaged), true);
  await app.evaluate(({ app, dialog, BrowserWindow }, { config, phase, deviceScale }) => {
    const fs = process.getBuiltinModule("fs");
    const path = process.getBuiltinModule("path");
    const { createRequire } = process.getBuiltinModule("module");
    const appRequire = createRequire(path.join(app.getAppPath(), "package.json"));
    const { MigrationProtocolClient } = appRequire("./desktop/migration-protocol.cjs");
    const request = MigrationProtocolClient.prototype.request;
    let lost = false;
    let importConfirmations = 0;
    globalThis.__migrationE2eCommands = [];
    MigrationProtocolClient.prototype.request = async function (command, args) {
      globalThis.__migrationE2eCommands.push(command);
      const result = await request.call(this, command, args);
      if (command === "PREPARE" && result.accepted) {
        fs.writeFileSync(path.join(config.output, "prepared-manifest.json"), JSON.stringify(result.manifest));
      }
      if (command === "RECOVER_RECEIPT") fs.writeFileSync(path.join(config.output, `${phase}-receipt.json`), JSON.stringify(result));
      if (phase === "lost-reply" && command === "IMPORT" && result.completed && !lost) {
        lost = true;
        fs.writeFileSync(path.join(config.output, "committed-receipt.json"), JSON.stringify(result));
        // Test-only transport failure AFTER the real engine's PostgreSQL commit. No product hook.
        throw Object.assign(new Error("MIGRATION_ENGINE_CLOSED"), { code: "MIGRATION_ENGINE_CLOSED" });
      }
      return result;
    };
    dialog.showOpenDialog = async (_window, options) => ({ canceled: false, filePaths: [
      options.properties.includes("openDirectory") ? config.backups :
        options.filters?.some((filter) => filter.extensions.includes("json")) ? config.plan : config.source,
    ] });
    dialog.showMessageBox = async (_window, options) => {
      fs.appendFileSync(path.join(config.output, `${phase}-dialogs.jsonl`), JSON.stringify({ message: options.message, buttons: options.buttons }) + "\n");
      if (phase === "rollback" && options.buttons?.includes("Importar datos") && importConfirmations++ === 0) return { response: 0 };
      return { response: options.buttons?.length > 1 ? 1 : 0 };
    };
    // Keep approximately the same physical desktop area at both Windows-style scale factors.
    BrowserWindow.getAllWindows()[0].setSize(Math.round(1480 / deviceScale), Math.round(960 / deviceScale));
  }, { config, phase, deviceScale });
  page = await app.firstWindow();
  page.setDefaultTimeout(60_000);
  assert.equal(await page.evaluate(() => devicePixelRatio), deviceScale);
  await expect(page.getByRole("heading", { name: "Migración de datos", exact: true })).toBeVisible();
  if (phase !== "recover") {
  await page.getByRole("button", { name: "Abrir copia", exact: true }).first().click();
  await expect(page.locator(".data-table tbody tr").first()).toBeVisible();
  await page.getByRole("button", { name: "Abrir plan", exact: true }).click();
  await expect(page.locator(".status-bar")).not.toContainText("Procesando…");
  await page.getByRole("button", { name: "Simulación", exact: true }).click();
  await page.getByRole("button", { name: "Simular migración", exact: true }).click();
  await expect(page.getByText("Simulación sin bloqueos", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Destino e importación", exact: true }).click();
  }
  if (["recover", "receipt-150"].includes(phase)) {
    if (phase === "recover") {
      await expect(page.locator(".pending-receipt")).toContainText(config.companyId);
      await expect(page.locator(".pending-receipt")).toContainText(config.storeId);
      assert.equal(await page.getByRole("button", { name: "Comprobar destino", exact: true }).count(), 0);
    } else {
      await selectTarget();
      // A fresh process without the pending marker has no in-memory completion state.
      // The committed database itself must reject preparation for a second import.
      await page.getByRole("button", { name: "Comprobar destino", exact: true }).click();
      await expect(page.getByRole("button", { name: "Preparar copia de seguridad", exact: true })).toBeDisabled();
      await expect(page.getByText("Destino no apto", { exact: true })).toBeVisible();
      await screenshot("duplicate-blocked");
    }
    await page.getByRole("button", { name: "Consultar comprobante (solo lectura)", exact: true }).click();
    await expect(page.getByText("Importación confirmada mediante el comprobante guardado en la tienda.", { exact: true })).toBeVisible();
    const committed = JSON.parse(fs.readFileSync(path.join(config.output, "committed-receipt.json"), "utf8"));
    const recovered = JSON.parse(fs.readFileSync(path.join(config.output, `${phase}-receipt.json`), "utf8"));
    assert.equal(recovered.receipt.migrationId, committed.migrationId);
    if (phase === "recover") assert.deepEqual(await app.evaluate(() => globalThis.__migrationE2eCommands), ["RECOVER_RECEIPT"]);
    else await expect(page.getByText(committed.migrationId, { exact: true })).toBeVisible();
    await expect(page.getByRole("heading", { name: "Resultado de la conciliación", exact: true })).toBeVisible();
    assert.equal(await page.getByRole("button", { name: "Importar datos…", exact: true }).count(), 0);
    await layoutAndTranslations();
    if (phase !== "recover") await expect(page.getByRole("button", { name: "Preparar copia de seguridad", exact: true })).toBeDisabled();
  } else {
    await selectTarget();
    await page.getByRole("button", { name: "Comprobar destino", exact: true }).click();
    await expect(page.getByText("Destino apto", { exact: true })).toBeVisible();
    await page.getByRole("button", { name: "Preparar copia de seguridad", exact: true }).click();
    await expect(page.getByRole("button", { name: "Importar datos…", exact: true })).toBeEnabled({ timeout: 180_000 });
    await screenshot("prepared");
    await page.getByRole("button", { name: "Importar datos…", exact: true }).click();
    if (phase === "rollback") {
      await expect(page.getByRole("button", { name: "Importar datos…", exact: true })).toBeEnabled();
      assert.equal(await app.evaluate(() => globalThis.__migrationE2eCommands.filter((command) => command === "IMPORT").length), 0,
        "Native Cancel must not invoke the import engine");
      await page.getByRole("button", { name: "Importar datos…", exact: true }).click();
    }
    await expect(page.getByRole("alert").filter({ hasText: /Código técnico/ })).toBeVisible({ timeout: 240_000 });
    await expect(page.getByText("Migración completada", { exact: true })).toHaveCount(0);
    if (phase === "lost-reply") assert.equal(fs.existsSync(path.join(config.output, "committed-receipt.json")), true);
    await screenshot("fault");
  }
  fs.writeFileSync(path.join(config.output, `${phase}-verified.json`), JSON.stringify({ phase, deviceScale, packageSha256: packageHash, engineSha256: engineHash, packaged: true }));
} catch (error) {
  if (page) {
    await page.screenshot({ path: path.join(config.output, `${phase}-failure.png`), fullPage: true }).catch(() => {});
    fs.writeFileSync(path.join(config.output, `${phase}-failure-dom.txt`), await page.locator("body").innerText().catch(() => "page unavailable"));
  }
  throw error;
} finally {
  await app.close();
  assert.equal(hash(asar), packageHash, "Packaged application must remain unmodified by test instrumentation");
}

async function selectTarget() {
  const company = page.locator("#company-id");
  const store = page.locator("#store-id");
  if (await company.evaluate((element) => element.tagName) === "SELECT") {
    await company.selectOption(config.companyId);
    await store.selectOption(config.storeId);
  } else {
    await company.fill(config.companyId);
    await store.fill(config.storeId);
  }
}

async function screenshot(name) {
  await page.screenshot({ path: path.join(config.output, `${phase}-${name}.png`), fullPage: true });
}

async function layoutAndTranslations() {
  const localeLabels = { es: "Idioma", en: "Language", zh: "语言" };
  let previous = "es";
  for (const locale of ["es", "en", "zh"]) {
    await page.getByRole("combobox", { name: localeLabels[previous], exact: true }).selectOption(locale);
    await expect(page.locator("html")).toHaveAttribute("lang", locale);
    await expect(page.getByRole("heading", { name: { es: "Resultado de la conciliación", en: "Reconciliation result", zh: "核对结果" }[locale], exact: true })).toBeVisible();
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(2);
    const wrappedNumericCells = await page.locator(".pending-receipt .data-table tbody tr, .completed-state .data-table tbody tr").evaluateAll((rows) =>
      rows.flatMap((row) => [...row.querySelectorAll("td")].slice(0, 5).filter((cell) => {
        const range = document.createRange(); range.selectNodeContents(cell);
        return range.getClientRects().length > 1;
      }).map((cell) => cell.textContent)));
    assert.deepEqual(wrappedNumericCells, [], "Reconciliation numeric values must not wrap at device scaling");
    await screenshot(`${locale}-${Math.round(deviceScale * 100)}`);
    previous = locale;
  }
  await page.getByRole("combobox", { name: localeLabels[previous], exact: true }).selectOption("es");
}
