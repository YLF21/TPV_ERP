import assert from "node:assert/strict";
import fs from "node:fs/promises";
import crypto from "node:crypto";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { _electron as electron, expect as baseExpect } from "@playwright/test";

// Usage: node scripts/migration-party-review-packaged-smoke.mjs <packaged exe> <synthetic fixture directory>
// The only substituted APIs are native file dialogs. IPC, Java engine and plan persistence remain real.
const frontend = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const qa = path.join(frontend, "output", "playwright");
const executable = path.resolve(process.argv[2] ?? "");
const output = path.resolve(process.argv[3] ?? "");
assert.equal(path.dirname(output), qa, "Use a dedicated output/playwright/party-review-* directory");
assert.match(path.basename(output), /^party-review-[a-f0-9]{32}$/);
assert.equal(path.basename(executable), "Migración de datos.exe");
const source = path.join(output, "party-review-synthetic.BHB");
const savedPlan = path.join(output, "party-review-plan.json");
const excludedPlan = path.join(output, "excluded-customer-plan.json");
const restoredPlan = path.join(output, "restored-customer-plan.json");
const profile = path.join(output, "profile");
const reviewedLegalName = "Entidad Pública Ficticia de Pruebas";
assert.ok((await fs.stat(source)).isFile());
await fs.mkdir(profile, { recursive: false });
const hash = async file => crypto.createHash("sha256").update(await fs.readFile(file)).digest("hex");
const packageHash = await hash(path.join(path.dirname(executable), "resources", "app.asar"));
const environment = { ...process.env, TPV_MIGRATION_PROFILE_DIRECTORY: profile };
for (const key of Object.keys(environment)) if (/^(TPV_DB_|PG|JDBC_)/.test(key)) delete environment[key];
delete environment.ELECTRON_RUN_AS_NODE;
const app = await electron.launch({ executablePath: executable, env: environment, timeout: 60_000 });
const expect = baseExpect.configure({ timeout: 60_000 });
let page;
try {
  assert.equal(await app.evaluate(({ app }) => app.isPackaged), true);
  await app.evaluate(({ dialog }, files) => {
    let lastPlan = files.savedPlan;
    let saves = 0;
    dialog.showOpenDialog = async (_window, options) => ({ canceled: false, filePaths: [
      options.filters?.some(filter => filter.extensions.includes("json")) ? lastPlan : files.source,
    ] });
    dialog.showSaveDialog = async (_window, options) => {
      if (options.defaultPath !== "migracion-datos-plan.json") throw Error("Unexpected native save dialog");
      lastPlan = [files.savedPlan, files.excludedPlan, files.restoredPlan][saves++];
      assertSavePath(lastPlan);
      return { canceled: false, filePath: lastPlan };
    };
    function assertSavePath(file) { if (!file) throw Error("Unexpected additional plan save"); }
  }, { source, savedPlan, excludedPlan, restoredPlan });
  page = await app.firstWindow();
  page.setDefaultTimeout(60_000);
  await expect(page.getByRole("heading", { name: "Migración de datos", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Abrir copia", exact: true }).first().click();
  await page.locator(".section-nav").getByRole("button", { name: "Incidencias" }).click();
  const review = page.locator(".party-review");
  await expect(review.getByRole("heading", { name: "Revisión de titulares" })).toBeVisible();
  await expect(review.getByText("F-01", { exact: false }).first()).toBeVisible();
  await expect(review.getByText("F-02", { exact: false }).first()).toBeVisible();
  await expect(review.getByText(/2 casos/).first()).toBeVisible();
  await expect(review.getByText(/Synthetic party 1/).first()).toBeVisible();
  await expect(review.getByText("B00000000").first()).toBeVisible();
  await page.screenshot({ path: path.join(output, "before-review.png"), fullPage: true });

  await review.getByRole("button", { name: "Unificar clientes con este CIF" }).click();
  await expect(review.getByRole("combobox", { name: "Titular final · cliente:2" })).toHaveValue("cliente:1");
  await expect(review.getByRole("combobox", { name: "Tipo de documento" })).toHaveValue("CIF");
  await expect(review.getByRole("textbox", { name: "CIF / documento" })).toHaveValue("B00000000");
  const secondaryRow = review.getByRole("row").filter({ has: page.getByRole("rowheader", { name: /cliente:2\b/ }) });
  await expect(secondaryRow).toHaveCount(1);
  await secondaryRow.getByRole("button", { name: /^Escribir razón social/ }).click();
  const legalName = review.getByRole("textbox", { name: "Razón social" });
  await expect(legalName).toBeFocused();
  await legalName.fill(reviewedLegalName);
  await expect(legalName).toHaveValue(reviewedLegalName);
  await review.getByRole("button", { name: "Revisar cambios" }).click();
  await expect(review.getByText(`${reviewedLegalName} · CIF B00000000`)).toBeVisible();
  await page.screenshot({ path: path.join(output, "review-before-save.png"), fullPage: true });
  await review.getByRole("button", { name: "Validar y confirmar caso" }).click();
  await expect(review.getByText(/pendiente de guardar en archivo/)).toBeVisible();
  await expect(review.getByRole("button", { name: /Cliente · F-01/ })).toContainText("Resuelto");
  await expect(review.getByRole("button", { name: /Cliente · F-02/ })).toContainText("Pendiente");
  await review.getByRole("button", { name: "Guardar plan", exact: true }).click();
  await expect(review.getByText("Caso guardado en el archivo del plan.")).toBeVisible();
  const saved = JSON.parse(await fs.readFile(savedPlan, "utf8"));
  assert.equal(saved.format, "MIGRACION_DATOS_PLAN_V1");
  assert.deepEqual(saved.plan.partyReviews, [{ members: ["cliente:1", "cliente:2"], primary: "cliente:1",
    legalName: reviewedLegalName, documentType: "CIF", documentNumber: "B00000000" }]);
  // Check the Java response itself: the plan file and the textbox can both be correct while Windows stdout loses accents.
  const checked = await page.evaluate(plan => window.migration.command("PARTY_REVIEW", { plan, page: 0, size: 50 }), saved.plan);
  const confirmed = checked.cases.find(entry => entry.id === "F-01");
  assert.equal(confirmed?.resolved, true);
  assert.deepEqual(confirmed.members.map(member => member.legalName), [reviewedLegalName, reviewedLegalName]);

  await page.getByRole("button", { name: "Abrir plan", exact: true }).click();
  await expect(review.getByRole("textbox", { name: "Razón social" })).toHaveValue(reviewedLegalName);
  await expect(review.getByRole("combobox", { name: "Tipo de documento" })).toHaveValue("CIF");
  await expect(review.getByRole("textbox", { name: "CIF / documento" })).toHaveValue("B00000000");
  await expect(review.locator(".party-review-detail tbody tr")).toHaveCount(2);
  await expect(review.getByRole("rowheader", { name: /cliente:1\b/ })).toHaveCount(1);
  await expect(review.getByRole("rowheader", { name: /cliente:2\b/ })).toHaveCount(1);
  await expect(review.getByText("Synthetic street 1")).toBeVisible();
  await expect(review.getByText("Synthetic street 2")).toBeVisible();
  await expect(review.getByText("B00000000").first()).toBeVisible();
  await expect(review.getByText("Synthetic party 1").first()).toBeVisible();
  await expect(review.getByRole("button", { name: /Cliente · F-02/ })).toContainText("Pendiente");
  await page.screenshot({ path: path.join(output, "reopened-review.png"), fullPage: true });
  await review.getByRole("button", { name: /Cliente · F-02/ }).click();
  await review.getByRole("checkbox", { name: "Excluir esta fuente · cliente:3", exact: true }).check();
  await review.getByRole("button", { name: "Revisar exclusión", exact: true }).click();
  await review.getByRole("button", { name: "Confirmar exclusión del plan", exact: true }).click();
  await expect(review.getByRole("button", { name: "Deshacer exclusión · cliente:3", exact: true })).toBeVisible();
  await review.getByRole("button", { name: "Guardar plan", exact: true }).click();
  await expect.poll(async () => { try { return JSON.parse(await fs.readFile(excludedPlan, "utf8")).plan.sourceOnlyTypoCustomers; } catch { return null; } }).toEqual([3]);
  const afterExclusion = JSON.parse(await fs.readFile(excludedPlan, "utf8"));
  assert.deepEqual(afterExclusion.plan, { ...saved.plan, sourceOnlyTypoCustomers: [3] });
  await page.getByRole("button", { name: "Abrir plan", exact: true }).click();
  await expect(review.getByRole("button", { name: /Cliente · F-02/ })).toHaveCount(0);
  await review.getByRole("button", { name: "Deshacer exclusión · cliente:3", exact: true }).click();
  await expect(review.getByRole("button", { name: /Cliente · F-02/ })).toContainText("Pendiente");
  await expect(review.getByRole("button", { name: /Cliente · F-01/ })).toContainText("Resuelto");
  await review.getByRole("button", { name: "Guardar plan", exact: true }).click();
  await expect.poll(async () => {
    try { return JSON.parse(await fs.readFile(restoredPlan, "utf8")).plan.sourceOnlyTypoCustomers ?? []; }
    catch { return null; }
  }).toEqual([]);
  const { sourceOnlyTypoCustomers: _removed, ...restored } = JSON.parse(await fs.readFile(restoredPlan, "utf8")).plan;
  assert.deepEqual(restored, saved.plan);
  await fs.writeFile(path.join(output, "party-review-verified.json"), JSON.stringify({ packaged: true,
    packageSha256: packageHash, sourceSha256: await hash(source), planSha256: await hash(savedPlan), cases: 2,
    confirmed: 1, unresolved: 1, typoExclusionRoundTrip: true, imported: false }, null, 2));
  console.log(`PARTY_REVIEW_PACKAGED_VERIFIED ${output}`);
} catch (error) {
  if (page) {
    await page.screenshot({ path: path.join(output, "failure.png"), fullPage: true }).catch(() => {});
    await fs.writeFile(path.join(output, "failure-dom.txt"), await page.locator("body").innerText().catch(() => "unavailable"));
  }
  throw error;
} finally {
  await app.close();
  assert.equal(await hash(path.join(path.dirname(executable), "resources", "app.asar")), packageHash,
    "The packaged app must remain unchanged by the smoke test");
}
