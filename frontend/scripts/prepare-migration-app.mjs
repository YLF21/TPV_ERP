import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import desktopBuild from "../build/desktop-build-config.cjs";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const metadata = desktopBuild.readBuildMetadata(root, true);
const dist = path.join(root, "apps/app-migration/dist");
const jar = path.resolve(root, "../tools/data-migrator/target/migracion-datos.jar");
const runtime = process.env.TPV_MIGRATION_RUNTIME;
if (!fs.existsSync(path.join(dist, "index.html")) || !fs.existsSync(jar)) {
  throw new Error("Compile la pantalla y el motor de Migración de datos antes de empaquetar.");
}
if (!runtime || !path.isAbsolute(runtime) || !fs.existsSync(path.join(runtime, "bin/java.exe"))
    || fs.lstatSync(runtime).isSymbolicLink()) {
  throw new Error("TPV_MIGRATION_RUNTIME debe indicar una carpeta absoluta con el runtime Java de Windows.");
}
const release = fs.readFileSync(path.join(runtime, "release"), "utf8");
if (Number(release.match(/^JAVA_VERSION="(\d+)/m)?.[1] ?? 0) < 25) throw new Error("El motor requiere Java 25 o superior.");
const stagingRoot = path.join(root, "desktop-staging");
const staging = path.join(stagingRoot, "migration");
if (path.dirname(path.resolve(staging)) !== path.resolve(stagingRoot) || path.basename(staging) !== "migration"
    || (fs.existsSync(stagingRoot) && fs.lstatSync(stagingRoot).isSymbolicLink())
    || (fs.existsSync(staging) && fs.lstatSync(staging).isSymbolicLink())) throw new Error("Staging técnico no válido.");
fs.rmSync(staging, { recursive: true, force: true });
fs.mkdirSync(path.join(staging, "desktop"), { recursive: true });
for (const name of ["migration-main.cjs", "migration-preload.cjs", "migration-protocol.cjs", "migration-profile.cjs"]) {
  fs.copyFileSync(path.join(root, "desktop", name), path.join(staging, "desktop", name));
}
fs.mkdirSync(path.join(staging, "shared"));
fs.copyFileSync(path.join(root, "shared/iso-country-codes.json"), path.join(staging, "shared/iso-country-codes.json"));
fs.cpSync(dist, path.join(staging, "apps/app-migration/dist"), { recursive: true, filter: (file) => !file.endsWith(".map") });
fs.mkdirSync(path.join(staging, "engine"));
fs.copyFileSync(jar, path.join(staging, "engine/migracion-datos.jar"));
fs.cpSync(runtime, path.join(staging, "runtime"), { recursive: true, dereference: false });
fs.writeFileSync(path.join(staging, "package.json"), JSON.stringify({ name: "tpv-erp-data-migration", version: metadata.version,
  private: true, description: "Migración de datos", author: "TPV ERP", main: "desktop/migration-main.cjs",
  tpvBuild: { electronVersion: metadata.electronVersion } }, null, 2) + "\n");
fs.mkdirSync(path.join(staging, "node_modules"));
fs.writeFileSync(path.join(staging, "package-lock.json"), JSON.stringify({ name: "tpv-erp-data-migration", version: metadata.version,
  lockfileVersion: 3, requires: true, packages: { "": { name: "tpv-erp-data-migration", version: metadata.version } } }, null, 2) + "\n");
console.log("Paquete técnico preparado: desktop-staging/migration");
