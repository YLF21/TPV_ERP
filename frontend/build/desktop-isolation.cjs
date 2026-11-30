const path = require("node:path");
const fs = require("node:fs");

// Migration history belongs to the ERP. The standalone import engine and its
// desktop entrypoints belong only to the technician package.
const technicianPackageExclusions = Object.freeze([
  "!**/migration-*.cjs",
  "!apps/app-migration{,/**}",
  "!**/data-migrator{,/**}",
  "!**/migracion-datos.jar",
  "!**/Migracion-Datos-*.exe",
  "!**/Migración de datos.exe"
]);

function isTechnicianArtifact(relativePath) {
  const normalized = relativePath.replaceAll("\\", "/");
  const segments = normalized.toLowerCase().split("/");
  const filename = path.posix.basename(normalized);
  return segments.includes("app-migration") || segments.includes("data-migrator")
    || /^migration-.*\.cjs$/i.test(filename)
    || /^migracion-datos\.jar$/i.test(filename)
    || /^(?:Migracion-Datos-.*|Migración de datos)\.exe$/i.test(filename);
}

function assertConsumerPackagePaths(paths, title) {
  for (const file of paths) {
    if (isTechnicianArtifact(file)) {
      throw new Error(`${title}: herramienta técnica de migración prohibida en el paquete de usuario: ${file}`);
    }
  }
}

function assertConsumerPackageDirectory(directory, title) {
  assertConsumerPackagePaths(fs.readdirSync(directory, { recursive: true }).map(String), title);
}

module.exports = { technicianPackageExclusions, isTechnicianArtifact, assertConsumerPackagePaths, assertConsumerPackageDirectory };
