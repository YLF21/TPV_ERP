const { readBuildMetadata, writeArtifactChecksums } = require("./desktop-build-config.cjs");
const metadata = readBuildMetadata();

module.exports = {
  appId: "com.tpverp.tools.migration", productName: "Migración de datos",
  artifactName: "Migracion-Datos-${version}-${arch}.${ext}",
  directories: { app: ".", output: "../../output/technician/migration" },
  files: ["desktop/migration-*.cjs", "shared/iso-country-codes.json", "apps/app-migration/dist/**/*", "package.json", "!**/*.map", "!**/.env*", "!node_modules/**"],
  extraResources: [{ from: "engine", to: "engine" }, { from: "runtime", to: "runtime" }],
  extraMetadata: { name: "tpv-erp-data-migration", version: metadata.version, main: "desktop/migration-main.cjs", dependencies: {} },
  asar: true, electronVersion: metadata.electronVersion, npmRebuild: false, publish: null,
  win: { target: [{ target: "dir", arch: ["x64"] }] },
  afterAllArtifactBuild: writeArtifactChecksums,
};
