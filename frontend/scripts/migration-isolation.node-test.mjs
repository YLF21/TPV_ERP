import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { execFileSync } from "node:child_process";
import { createRequire } from "node:module";
import { test } from "node:test";
import isolation from "../build/desktop-isolation.cjs";
import desktopBuild from "../build/desktop-build-config.cjs";
import migrationBuild from "../build/electron-builder.migration.cjs";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const technicianFiles = [
  "desktop/migration-main.cjs", "desktop/migration-preload.cjs",
  "desktop/migration-profile.cjs", "desktop/migration-protocol.cjs"
];

test("user packages reject migration entrypoints, engine and UI, not historical consultation", () => {
  for (const filename of [...technicianFiles, "/apps/app-migration/dist/index.html",
    "resources/engine/migracion-datos.jar", "resources/app.asar.unpacked/desktop/migration-main.cjs",
    "resources/tools/data-migrator/private.txt", "Migración de datos.exe", "Migracion-Datos-1.0.0-x64.exe"]) {
    assert.throws(() => isolation.assertConsumerPackagePaths([filename], "Ventas"), /herramienta técnica/);
    assert.throws(() => isolation.assertConsumerPackagePaths([filename.replaceAll("/", "\\").toUpperCase()], "Gestión"), /herramienta técnica/);
  }
  assert.doesNotThrow(() => isolation.assertConsumerPackagePaths([
    "desktop/preload.cjs", "desktop/main-gestion.cjs", "apps/app-gestion/dist/index.html",
    "apps/app-gestion/dist/assets/MigrationHistoryScreen-123.js",
    "apps/app-gestion/dist/assets/OpeningDebtsPanel-123.js"
  ], "Gestión"));
});

test("technician package excludes workspace dependencies from Electron automatic collection", () => {
  assert.ok(migrationBuild.files.includes("!node_modules/**"));
  assert.ok(migrationBuild.files.includes("shared/iso-country-codes.json"));
  const countryCodes = JSON.parse(fs.readFileSync(path.join(root, "shared/iso-country-codes.json"), "utf8")).split(" ");
  assert.ok(countryCodes.includes("ES") && countryCodes.includes("FR"));
  assert.equal(countryCodes.length, new Set(countryCodes).size);
  assert.deepEqual(migrationBuild.extraMetadata.dependencies, {});
  assert.deepEqual(migrationBuild.extraResources.map(({ to }) => to).sort(), ["engine", "runtime"]);
});

test("technician staging carries the ISO catalog required by its desktop protocol", () => {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), "migration-country-staging-"));
  const frontend = path.join(temporary, "frontend");
  try {
    const write = (relative, content) => {
      const target = path.join(temporary, relative);
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, content);
    };
    for (const relative of ["scripts/prepare-migration-app.mjs", "build/desktop-build-config.cjs", "build/desktop-isolation.cjs",
      "desktop/migration-main.cjs", "desktop/migration-preload.cjs", "desktop/migration-protocol.cjs", "desktop/migration-profile.cjs",
      "shared/iso-country-codes.json"]) write(`frontend/${relative}`, fs.readFileSync(path.join(root, relative)));
    write("frontend/package.json", JSON.stringify({ version: "1.0.0", devDependencies: { electron: "1.0.0" } }));
    write("frontend/package-lock.json", JSON.stringify({ packages: {
      "": { version: "1.0.0", devDependencies: { electron: "1.0.0" } },
      "node_modules/electron": { version: "1.0.0" }
    } }));
    write("frontend/node_modules/electron/package.json", JSON.stringify({ version: "1.0.0" }));
    write("frontend/apps/app-migration/dist/index.html", "fixture");
    write("tools/data-migrator/target/migracion-datos.jar", "fixture");
    write("runtime/bin/java.exe", "fixture");
    write("runtime/release", 'JAVA_VERSION="25"\n');
    execFileSync(process.execPath, [path.join(frontend, "scripts/prepare-migration-app.mjs")], {
      cwd: frontend, windowsHide: true, env: { ...process.env, TPV_MIGRATION_RUNTIME: path.join(temporary, "runtime") }
    });
    const staged = path.join(frontend, "desktop-staging/migration");
    const appRequire = createRequire(path.join(staged, "desktop/migration-protocol.cjs"));
    const stagedProtocol = appRequire("./migration-protocol.cjs");
    assert.equal(stagedProtocol.validatePlanDocument({ format: "MIGRACION_DATOS_PLAN_V1",
      plan: { version: 1, sourceSha256: "A".repeat(64), rules: [], conversions: { customerDefaultCountry: "ES" } },
      resolution: null }).plan.conversions.customerDefaultCountry, "ES");
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
});

test("both customer builder configurations exclude the technician tool even with stale staging", () => {
  for (const app of ["venta", "gestion"]) {
    const config = desktopBuild.createDesktopConfig(app);
    for (const exclusion of isolation.technicianPackageExclusions) assert.ok(config.files.includes(exclusion));
    assert.equal(config.extraMetadata.main, `desktop/main-${app}.cjs`);
  }
  const manifest = JSON.parse(fs.readFileSync(path.join(root, "package.json"), "utf8"));
  assert.ok(!manifest.scripts["package:desktop"].includes("migration"));
  assert.ok(!manifest.scripts["package:installer"].includes("migration"));
  for (const app of ["venta", "gestion"]) {
    assert.ok(manifest.scripts[`package:desktop:${app}`].endsWith(`node scripts/check-desktop-packages.mjs ${app}`));
    assert.ok(manifest.scripts[`package:installer:${app}`].endsWith(`node scripts/check-desktop-packages.mjs --installer ${app}`));
  }
});

for (const app of ["venta", "gestion"]) {
  test(`${app} actual staging script omits technician code and preserves business files`, () => {
    const temporary = fs.mkdtempSync(path.join(os.tmpdir(), "migration-isolation-test-"));
    try {
      const write = (relative, content) => {
        const file = path.join(temporary, relative);
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(file, content);
      };
      for (const relative of ["scripts/prepare-desktop-app.mjs", "build/desktop-build-config.cjs", "build/desktop-isolation.cjs"]) {
        write(relative, fs.readFileSync(path.join(root, relative)));
      }
      write("package.json", JSON.stringify({ version: "1.0.0", devDependencies: { electron: "1.0.0" } }));
      write("package-lock.json", JSON.stringify({ packages: {
        "": { version: "1.0.0", devDependencies: { electron: "1.0.0" } },
        "node_modules/electron": { version: "1.0.0" }
      } }));
      write("node_modules/electron/package.json", JSON.stringify({ version: "1.0.0" }));
      for (const relative of [...technicianFiles, "desktop/main.cjs", "desktop/preload.cjs",
        "desktop/main-venta.cjs", "desktop/main-gestion.cjs", "desktop/normal.test.cjs"]) write(relative, "fixture");
      write(`apps/app-${app}/dist/index.html`, "fixture");
      write(`apps/app-${app}/dist/assets/MigrationHistoryScreen-123.js`, "fixture");
      write("branding/app-venta.ico", "fixture business icon");
      write("branding/app-gestion.ico", "fixture business icon");
      write("apps/app-migration/dist/index.html", "technician only");
      // A previous staging copy must not leak into the regenerated customer app.
      write(`desktop-staging/${app}/desktop/migration-main.cjs`, "stale technician file");
      execFileSync(process.execPath, [path.join(temporary, "scripts/prepare-desktop-app.mjs"), app], { cwd: temporary, windowsHide: true });
      const staged = path.join(temporary, "desktop-staging", app);
      const files = fs.readdirSync(staged, { recursive: true }).map(String);
      isolation.assertConsumerPackagePaths(files, app);
      for (const relative of technicianFiles) assert.equal(fs.existsSync(path.join(staged, relative)), false);
      assert.ok(fs.existsSync(path.join(staged, `desktop/main-${app}.cjs`)));
      assert.ok(fs.existsSync(path.join(staged, "desktop/preload.cjs")));
      assert.ok(fs.existsSync(path.join(staged, `apps/app-${app}/dist/assets/MigrationHistoryScreen-123.js`)));
      assert.ok(fs.existsSync(path.join(staged, `branding/app-${app}.ico`)));
      assert.equal(fs.existsSync(path.join(staged, "desktop/normal.test.cjs")), false);
    } finally {
      fs.rmSync(temporary, { recursive: true, force: true });
    }
  });
}

test("ERP desktop has no migration IPC or preload bridge; tool owns its separate entrypoint", () => {
  for (const relative of ["desktop/main.cjs", "desktop/preload.cjs", "desktop/main-venta.cjs", "desktop/main-gestion.cjs"]) {
    const source = fs.readFileSync(path.join(root, relative), "utf8");
    assert.doesNotMatch(source, /migration:|migration-(?:main|preload|protocol)\.cjs/);
  }
  const source = fs.readFileSync(path.join(root, "scripts/check-desktop-packages.mjs"), "utf8");
  assert.match(source, /assertConsumerPackagePaths\(files, app\.title\)/);
  assert.match(source, /assertConsumerPackageDirectory\(directory, app\.title\)/);
});

test("post-package resource scan rejects an engine outside the ASAR", () => {
  const temporary = fs.mkdtempSync(path.join(os.tmpdir(), "migration-resource-test-"));
  try {
    fs.mkdirSync(path.join(temporary, "resources", "engine"), { recursive: true });
    fs.writeFileSync(path.join(temporary, "resources", "app.asar"), "fixture");
    assert.doesNotThrow(() => isolation.assertConsumerPackageDirectory(temporary, "Gestión"));
    fs.writeFileSync(path.join(temporary, "resources", "engine", "migracion-datos.jar"), "fixture");
    assert.throws(() => isolation.assertConsumerPackageDirectory(temporary, "Gestión"), /herramienta técnica/);
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
});
