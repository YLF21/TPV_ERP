import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { randomUUID } from "node:crypto";
import { createRequire } from "node:module";
import { afterEach, describe, it } from "node:test";

const require = createRequire(import.meta.url);
const { configureMigrationProfile } = require("./migration-profile.cjs");
const roots = [];

function temporaryRoot() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), `tpv-migration-profile-${randomUUID()}-`));
  roots.push(root);
  return root;
}

function cleanup() {
  for (const root of roots.splice(0)) {
    const absolute = path.resolve(root);
    assert.equal(path.dirname(absolute), path.resolve(os.tmpdir()));
    assert.ok(path.basename(absolute).startsWith("tpv-migration-profile-"));
    const stat = fs.lstatSync(absolute);
    assert.ok(stat.isDirectory() && !stat.isSymbolicLink());
    fs.rmSync(absolute, { recursive: true, force: true });
  }
}

afterEach(cleanup);

function stubApp() {
  const paths = new Map();
  return { paths, setPath: (name, value) => paths.set(name, value) };
}

describe("configureMigrationProfile", () => {
  it("configures four separate directories under an existing profile root", () => {
    const root = temporaryRoot();
    const app = stubApp();

    const result = configureMigrationProfile(app, root);

    const expected = new Map([
      ["userData", path.join(root, "user-data")],
      ["sessionData", path.join(root, "session-data")],
      ["logs", path.join(root, "logs")],
      ["crashDumps", path.join(root, "crash-dumps")],
    ]);
    assert.deepEqual(app.paths, expected);
    assert.deepEqual(result, Object.fromEntries(expected));
    for (const directory of expected.values()) {
      const stat = fs.lstatSync(directory);
      assert.ok(stat.isDirectory() && !stat.isSymbolicLink());
    }
  });

  it("does nothing when no profile directory is supplied", () => {
    const app = stubApp();
    assert.equal(configureMigrationProfile(app), undefined);
    assert.equal(configureMigrationProfile(app, ""), undefined);
    assert.equal(app.paths.size, 0);
  });

  it("rejects relative, missing, file, and filesystem-root profile paths", () => {
    const root = temporaryRoot();
    const file = path.join(root, "not-a-directory");
    fs.writeFileSync(file, "fixture", { flag: "wx" });
    const app = stubApp();

    assert.throws(() => configureMigrationProfile(app, "relative-profile"), /MIGRATION_PROFILE_DIRECTORY_INVALID/);
    assert.throws(() => configureMigrationProfile(app, path.join(root, "missing")), /MIGRATION_PROFILE_DIRECTORY_INVALID/);
    assert.throws(() => configureMigrationProfile(app, file), /MIGRATION_PROFILE_DIRECTORY_INVALID/);
    assert.throws(() => configureMigrationProfile(app, path.parse(root).root), /MIGRATION_PROFILE_DIRECTORY_INVALID/);
    assert.equal(app.paths.size, 0);
  });

  it("rejects an existing child that is a file", () => {
    const root = temporaryRoot();
    fs.writeFileSync(path.join(root, "session-data"), "fixture", { flag: "wx" });
    const app = stubApp();

    assert.throws(() => configureMigrationProfile(app, root), /MIGRATION_PROFILE_PATH_INVALID/);
    assert.equal(app.paths.size, 0);
    assert.equal(app.paths.has("sessionData"), false);
  });

  it("rejects a symlinked profile root and child when the platform permits symlinks", (context) => {
    const root = temporaryRoot();
    const target = path.join(root, "real-profile");
    const profileLink = path.join(root, "linked-profile");
    const childRoot = path.join(root, "child-profile");
    const childTarget = path.join(root, "child-target");
    fs.mkdirSync(target);
    fs.mkdirSync(childRoot);
    fs.mkdirSync(childTarget);
    try {
      fs.symlinkSync(target, profileLink, "junction");
      fs.symlinkSync(childTarget, path.join(childRoot, "user-data"), "junction");
    } catch (error) {
      if (["EPERM", "EACCES", "UNKNOWN"].includes(error.code)) {
        context.skip("Windows symlink creation is not permitted in this environment");
        return;
      }
      throw error;
    }

    assert.throws(() => configureMigrationProfile(stubApp(), profileLink), /MIGRATION_PROFILE_DIRECTORY_INVALID/);
    assert.throws(() => configureMigrationProfile(stubApp(), childRoot), /MIGRATION_PROFILE_PATH_INVALID/);
  });
});
