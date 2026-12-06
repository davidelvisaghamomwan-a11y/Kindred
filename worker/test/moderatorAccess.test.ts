import assert from "node:assert/strict";
import test from "node:test";
import { hasAdminOrModeratorRecord } from "../src/firebaseAdmin.ts";
import type { FirebaseAdminBackend } from "../src/firebaseAdmin.ts";

function backendWith(paths: string[]): FirebaseAdminBackend {
  return {
    getDocument: async (path: string) => paths.includes(path) ? ({ name: path, fields: {} } as never) : null,
  } as unknown as FirebaseAdminBackend;
}

test("moderator records grant Worker moderation access", async () => {
  assert.equal(await hasAdminOrModeratorRecord(backendWith(["moderators/mod-1"]), "mod-1"), true);
});

test("administrator records retain Worker admin access", async () => {
  assert.equal(await hasAdminOrModeratorRecord(backendWith(["admins/admin-1"]), "admin-1"), true);
});

test("ordinary users without staff records are denied", async () => {
  assert.equal(await hasAdminOrModeratorRecord(backendWith([]), "user-1"), false);
});

test("moderator lookup is checked when no administrator record exists", async () => {
  const calls: string[] = [];
  const backend = {
    getDocument: async (path: string) => {
      calls.push(path);
      return path === "moderators/mod-2" ? ({ name: path, fields: {} } as never) : null;
    },
  } as unknown as FirebaseAdminBackend;
  assert.equal(await hasAdminOrModeratorRecord(backend, "mod-2"), true);
  assert.deepEqual(calls, ["admins/mod-2", "moderators/mod-2"]);
});
