import { spawn } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import electron from "electron";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
if (!fs.existsSync(path.join(root, "apps/app-migration/dist/index.html"))) {
  throw new Error("Compile Migración de datos con npm run build --workspace @tpverp/app-migration.");
}
if (!fs.existsSync(path.resolve(root, "../tools/data-migrator/target/migracion-datos.jar"))) {
  throw new Error("Compile el motor técnico antes de abrir Migración de datos.");
}
const desktop = spawn(electron, [path.join(root, "desktop/migration-main.cjs")], {
  cwd: root, windowsHide: true, shell: false, stdio: "ignore", env: process.env,
});
desktop.on("error", () => { process.exitCode = 1; });
desktop.on("exit", (code) => { process.exitCode = code ?? 1; });
process.on("SIGINT", () => desktop.kill());
