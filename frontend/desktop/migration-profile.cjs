const fs = require("node:fs");
const path = require("node:path");

const PROFILE_PATHS = Object.freeze({
  userData: "user-data",
  sessionData: "session-data",
  logs: "logs",
  crashDumps: "crash-dumps",
});

function configureMigrationProfile(app, directory) {
  if (directory === undefined || directory === null || directory === "") return undefined;
  if (typeof directory !== "string" || !path.isAbsolute(directory)) {
    throw new Error("MIGRATION_PROFILE_DIRECTORY_INVALID");
  }

  const root = path.resolve(directory);
  if (root === path.parse(root).root) throw new Error("MIGRATION_PROFILE_DIRECTORY_INVALID");

  let rootStat;
  try { rootStat = fs.lstatSync(root); }
  catch { throw new Error("MIGRATION_PROFILE_DIRECTORY_INVALID"); }
  if (!rootStat.isDirectory() || rootStat.isSymbolicLink()) {
    throw new Error("MIGRATION_PROFILE_DIRECTORY_INVALID");
  }

  const configured = {};
  for (const [key, name] of Object.entries(PROFILE_PATHS)) {
    const target = path.join(root, name);
    let stat;
    try { stat = fs.lstatSync(target); }
    catch (error) {
      if (error.code !== "ENOENT") throw new Error("MIGRATION_PROFILE_PATH_INVALID");
      try { fs.mkdirSync(target, { recursive: true }); }
      catch { throw new Error("MIGRATION_PROFILE_PATH_INVALID"); }
      try { stat = fs.lstatSync(target); }
      catch { throw new Error("MIGRATION_PROFILE_PATH_INVALID"); }
    }
    if (!stat.isDirectory() || stat.isSymbolicLink()) {
      throw new Error("MIGRATION_PROFILE_PATH_INVALID");
    }
    configured[key] = target;
  }
  for (const [key, target] of Object.entries(configured)) app.setPath(key, target);
  return configured;
}

module.exports = { configureMigrationProfile };
