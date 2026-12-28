import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { beforeEach, test } from "node:test";
import worker from "../src/index.js";

/** Just enough of an R2 bucket for the Worker: put with sha256 and onlyIf, head, get, list, delete. */
class FakeBucket {
  objects = new Map();

  async put(key, value, options = {}) {
    const bytes = Buffer.from(await new Response(value).arrayBuffer());
    if (options.sha256 && createHash("sha256").update(bytes).digest("hex") !== options.sha256) {
      throw new Error("The SHA-256 checksum you specified did not match what we received.");
    }
    if (options.onlyIf?.etagDoesNotMatch === "*" && this.objects.has(key)) return null;
    this.objects.set(key, { bytes, customMetadata: options.customMetadata ?? {} });
    return { key };
  }

  async head(key) {
    const object = this.objects.get(key);
    return object ? { customMetadata: object.customMetadata } : null;
  }

  async get(key) {
    const object = this.objects.get(key);
    if (!object) return null;
    return {
      json: async () => JSON.parse(object.bytes.toString()),
      body: new Uint8Array(object.bytes),
      size: object.bytes.length,
      customMetadata: object.customMetadata,
    };
  }

  async list({ prefix = "", cursor, limit = 1000 } = {}) {
    const keys = [...this.objects.keys()].filter((k) => k.startsWith(prefix)).sort()
      .filter((k) => cursor === undefined || k > cursor);
    const page = keys.slice(0, limit);
    return {
      objects: page.map((key) => ({ key, customMetadata: this.objects.get(key).customMetadata, uploaded: new Date(1_700_000_000_000) })),
      truncated: keys.length > limit,
      cursor: page.at(-1),
    };
  }

  async delete(keys) {
    for (const key of [keys].flat()) this.objects.delete(key);
  }
}

const sha = (text) => createHash("sha256").update(text).digest("hex");
const ADMIN = "admin-secret";
const TOKEN = "phone-secret";
const base = "https://relay.test";
let env;

function call(method, path, { headers = {}, body } = {}) {
  const init = { method, headers: { ...headers } };
  if (body !== undefined) {
    init.body = body;
    init.headers["Content-Length"] ??= String(Buffer.byteLength(body));
  }
  return worker.fetch(new Request(base + path, init), env);
}

const asPhone = (extra = {}) => ({ "X-Device-Id": "phone1", Authorization: `Bearer ${TOKEN}`, ...extra });
const asAdmin = { Authorization: `Bearer ${ADMIN}` };
const upload = (body, path = "/v1/chunks/1700000000/000001/audio.wav", headers = {}) =>
  call("PUT", path, { headers: asPhone({ "X-SHA256": sha(body), ...headers }), body });

beforeEach(async () => {
  env = { CHUNKS: new FakeBucket(), ADMIN_TOKEN: ADMIN };
  const register = await call("PUT", "/v1/admin/devices/phone1", {
    headers: asAdmin,
    body: JSON.stringify({ account: "alice", token_sha256: sha(TOKEN) }),
  });
  assert.equal(register.status, 200);
});

test("health check reaches the bucket", async () => {
  assert.equal((await call("GET", "/v1/health")).status, 200);
});

test("only the admin token can register a device", async () => {
  const record = JSON.stringify({ account: "bob", token_sha256: sha("x") });
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { body: record })).status, 401);
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { headers: asPhone(), body: record })).status, 401);
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { headers: asAdmin, body: record })).status, 200);
});

test("registering rejects bad names and hashes", async () => {
  const bad = { headers: asAdmin };
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { ...bad, body: "{" })).status, 400);
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { ...bad, body: JSON.stringify({ account: "../x", token_sha256: sha("x") }) })).status, 400);
  assert.equal((await call("PUT", "/v1/admin/devices/phone2", { ...bad, body: JSON.stringify({ account: "bob", token_sha256: "abc" }) })).status, 400);
});

test("a phone without the admin secret configured cannot register anything", async () => {
  env.ADMIN_TOKEN = undefined;
  const response = await call("PUT", "/v1/admin/devices/phone2", {
    headers: { Authorization: "Bearer " },
    body: JSON.stringify({ account: "bob", token_sha256: sha("x") }),
  });
  assert.equal(response.status, 401);
});

test("uploads need a registered device and the right token", async () => {
  const body = "audio";
  const path = "/v1/chunks/1700000000/000001/audio.wav";
  const headers = { "X-SHA256": sha(body) };
  assert.equal((await call("PUT", path, { headers, body })).status, 401);
  assert.equal((await call("PUT", path, { headers: { ...headers, "X-Device-Id": "phone1", Authorization: "Bearer wrong" }, body })).status, 401);
  assert.equal((await call("PUT", path, { headers: { ...headers, "X-Device-Id": "ghost", Authorization: `Bearer ${TOKEN}` }, body })).status, 401);
  assert.equal((await call("PUT", path, { headers: { ...headers, "X-Device-Id": "../phone1", Authorization: `Bearer ${TOKEN}` }, body })).status, 401);
  assert.equal(env.CHUNKS.objects.has("chunks/phone1/1700000000/000001/audio.wav"), false);
});

test("a good upload is stored under the device", async () => {
  assert.equal((await upload("audio")).status, 200);
  assert.ok(env.CHUNKS.objects.has("chunks/phone1/1700000000/000001/audio.wav"));
});

test("a wrong or missing checksum is refused and nothing is stored", async () => {
  const path = "/v1/chunks/1700000000/000001/audio.wav";
  assert.equal((await call("PUT", path, { headers: asPhone({ "X-SHA256": sha("other") }), body: "audio" })).status, 422);
  assert.equal((await call("PUT", path, { headers: asPhone(), body: "audio" })).status, 422);
  assert.equal(env.CHUNKS.objects.size, 1); // only the device record
});

test("an identical repeat succeeds and a different one conflicts", async () => {
  assert.equal((await upload("audio")).status, 200);
  assert.equal((await upload("audio")).status, 200);
  assert.equal((await upload("changed")).status, 409);
  const stored = env.CHUNKS.objects.get("chunks/phone1/1700000000/000001/audio.wav");
  assert.equal(stored.bytes.toString(), "audio");
});

test("paths outside the chunk layout are not found", async () => {
  assert.equal((await upload("x", "/v1/chunks/1700000000/000001/../../audio.wav")).status, 404);
  assert.equal((await upload("x", "/v1/chunks/abc/000001/audio.wav")).status, 404);
  assert.equal((await upload("x", "/v1/chunks/1700000000/000001/AUDIO.wav")).status, 404);
});

test("a phone cannot upload its own manifest", async () => {
  assert.equal((await upload("{}", "/v1/chunks/1700000000/000001/manifest.json")).status, 404);
});

test("a body without a length is refused", async () => {
  const response = await call("PUT", "/v1/chunks/1700000000/000001/audio.wav", {
    headers: asPhone({ "X-SHA256": sha("") }),
  });
  assert.equal(response.status, 400);
});

test("an oversized upload is refused before reading it", async () => {
  const response = await call("PUT", "/v1/chunks/1700000000/000001/audio.wav", {
    headers: asPhone({ "X-SHA256": sha("x"), "Content-Length": String(65 * 1024 * 1024) }),
    body: "x",
  });
  assert.equal(response.status, 400);
});

test("complete reports the stored files and writes a manifest only when all are present", async () => {
  await upload("audio");
  await upload("t,x\n", "/v1/chunks/1700000000/000001/motion.csv");
  const complete = (files) => call("POST", "/v1/chunks/1700000000/000001/complete", {
    headers: asPhone(),
    body: JSON.stringify({ files }),
  });

  const partial = await complete(["audio.wav", "motion.csv", "gps.csv"]);
  assert.equal(partial.status, 200);
  assert.deepEqual(Object.keys((await partial.json()).files).sort(), ["audio.wav", "motion.csv"]);
  assert.equal(env.CHUNKS.objects.has("chunks/phone1/1700000000/000001/manifest.json"), false);

  const full = await complete(["audio.wav", "motion.csv"]);
  assert.deepEqual((await full.json()).files, { "audio.wav": sha("audio"), "motion.csv": sha("t,x\n") });
  assert.ok(env.CHUNKS.objects.has("chunks/phone1/1700000000/000001/manifest.json"));
});

test("complete rejects malformed requests", async () => {
  const path = "/v1/chunks/1700000000/000001/complete";
  assert.equal((await call("POST", path, { headers: asPhone(), body: "{" })).status, 400);
  assert.equal((await call("POST", path, { headers: asPhone(), body: JSON.stringify({ files: ["../x.wav"] }) })).status, 400);
  assert.equal((await call("POST", "/v1/chunks/1/2/complete", { headers: asPhone(), body: "{}" })).status, 400);
});

test("the event log is replaced by each upload", async () => {
  assert.equal((await call("PUT", "/v1/events", { headers: asPhone(), body: "one" })).status, 200);
  assert.equal((await call("PUT", "/v1/events", { headers: asPhone(), body: "two" })).status, 200);
  assert.equal(env.CHUNKS.objects.get("events/phone1.log").bytes.toString(), "two");
});

test("devices cannot reach one another's folders", async () => {
  await call("PUT", "/v1/admin/devices/phone2", {
    headers: asAdmin,
    body: JSON.stringify({ account: "alice", token_sha256: sha("second") }),
  });
  const body = "audio";
  await call("PUT", "/v1/chunks/1700000000/000001/audio.wav", {
    headers: { "X-Device-Id": "phone2", Authorization: "Bearer second", "X-SHA256": sha(body) },
    body,
  });
  assert.ok(env.CHUNKS.objects.has("chunks/phone2/1700000000/000001/audio.wav"));
  assert.equal(env.CHUNKS.objects.has("chunks/phone1/1700000000/000001/audio.wav"), false);
});

// ---- collecting: pending, download, delete, administrator clients, revoking ----

const as = (id, token) => ({ "X-Admin-Id": id, Authorization: `Bearer ${token}` });
const chunkPath = "1700000000/000001";

async function sealedChunk(device = "phone1", headers = asPhone()) {
  const put = (name, body) => call("PUT", `/v1/chunks/${chunkPath}/${name}`, {
    headers: { ...headers, "X-SHA256": sha(body) }, body });
  await put("audio.wav", "audio");
  await put("motion.csv", "t,x");
  const done = await call("POST", `/v1/chunks/${chunkPath}/complete`, {
    headers, body: JSON.stringify({ files: ["audio.wav", "motion.csv"] }) });
  assert.equal(done.status, 200);
}

test("nothing is pending until a chunk is sealed", async () => {
  await upload("audio");
  const before = await (await call("GET", "/v1/admin/pending", { headers: asAdmin })).json();
  assert.deepEqual(before.chunks, []);
  await sealedChunk();
  const after = await (await call("GET", "/v1/admin/pending", { headers: asAdmin })).json();
  assert.deepEqual(after.chunks, [{
    device: "phone1", session: "1700000000", chunk: "000001",
    files: { "audio.wav": sha("audio"), "motion.csv": sha("t,x") },
    sealed_at: 1_700_000_000_000,
  }]);
  assert.equal(after.cursor, null);
});

test("the pending list is paged", async () => {
  for (let i = 0; i < 101; i++) {
    env.CHUNKS.objects.set(`pending/phone1/1/${String(i).padStart(6, "0")}`,
      { bytes: Buffer.alloc(0), customMetadata: { files: "{}" } });
  }
  const first = await (await call("GET", "/v1/admin/pending", { headers: asAdmin })).json();
  assert.equal(first.chunks.length, 100);
  assert.ok(first.cursor);
  const second = await (await call("GET", `/v1/admin/pending?cursor=${first.cursor}`, { headers: asAdmin })).json();
  assert.equal(second.chunks.length, 1);
  assert.equal(second.cursor, null);
});

test("a chunk with too many files is refused", async () => {
  const files = Array.from({ length: 13 }, (_, i) => `f${i}.csv`);
  const response = await call("POST", `/v1/chunks/${chunkPath}/complete`, {
    headers: asPhone(), body: JSON.stringify({ files }) });
  assert.equal(response.status, 400);
});

test("a collector downloads exactly what was stored", async () => {
  await sealedChunk();
  const response = await call("GET", `/v1/admin/chunks/phone1/${chunkPath}/audio.wav`, { headers: asAdmin });
  assert.equal(response.status, 200);
  assert.equal(response.headers.get("X-SHA256"), sha("audio"));
  assert.equal(await response.text(), "audio");
  assert.equal((await call("GET", `/v1/admin/chunks/phone1/${chunkPath}/gps.csv`, { headers: asAdmin })).status, 404);
});

test("phones cannot reach the administrator endpoints", async () => {
  await sealedChunk();
  assert.equal((await call("GET", "/v1/admin/pending", { headers: asPhone() })).status, 401);
  assert.equal((await call("GET", `/v1/admin/chunks/phone1/${chunkPath}/audio.wav`, { headers: asPhone() })).status, 401);
  assert.equal((await call("DELETE", `/v1/admin/chunks/phone1/${chunkPath}`, { headers: asPhone() })).status, 401);
  assert.equal((await call("GET", "/v1/admin/pending")).status, 401);
});

test("deleting a chunk removes its files, manifest and marker, and only those", async () => {
  await sealedChunk();
  await call("PUT", "/v1/events", { headers: asPhone(), body: "log" });
  const other = "/v1/chunks/1700000000/000002/audio.wav";
  await call("PUT", other, { headers: asPhone({ "X-SHA256": sha("next") }), body: "next" });

  const response = await call("DELETE", `/v1/admin/chunks/phone1/${chunkPath}`, { headers: asAdmin });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).removed, 3); // audio, motion, manifest
  const left = [...env.CHUNKS.objects.keys()].filter((k) => k.includes("000001"));
  assert.deepEqual(left, []);
  assert.ok(env.CHUNKS.objects.has("chunks/phone1/1700000000/000002/audio.wav"));
  assert.ok(env.CHUNKS.objects.has("events/phone1.log"));
  const pending = await (await call("GET", "/v1/admin/pending", { headers: asAdmin })).json();
  assert.deepEqual(pending.chunks, []);
});

test("deleting twice, or finishing an interrupted delete, succeeds", async () => {
  await sealedChunk();
  env.CHUNKS.objects.delete(`chunks/phone1/${chunkPath}/audio.wav`); // as if a delete was cut short
  assert.equal((await call("DELETE", `/v1/admin/chunks/phone1/${chunkPath}`, { headers: asAdmin })).status, 200);
  assert.equal((await call("DELETE", `/v1/admin/chunks/phone1/${chunkPath}`, { headers: asAdmin })).status, 200);
  assert.equal(env.CHUNKS.objects.has(`pending/phone1/${chunkPath}`), false);
});

test("an administrator client works with its own token and can be revoked", async () => {
  const register = (id, token, headers) => call("PUT", `/v1/admin/clients/${id}`, {
    headers, body: JSON.stringify({ token_sha256: sha(token) }) });
  assert.equal((await register("tablet", "tablet-secret", asAdmin)).status, 200);
  await sealedChunk();

  const client = as("tablet", "tablet-secret");
  assert.equal((await call("GET", "/v1/admin/pending", { headers: client })).status, 200);
  assert.equal((await call("DELETE", `/v1/admin/chunks/phone1/${chunkPath}`, { headers: client })).status, 200);
  // A client can pair phones but cannot mint other administrators.
  assert.equal((await call("PUT", "/v1/admin/devices/phone3", { headers: client,
    body: JSON.stringify({ account: "alice", token_sha256: sha("z") }) })).status, 200);
  assert.equal((await register("rival", "r", client)).status, 401);

  assert.equal((await call("DELETE", "/v1/admin/clients/tablet", { headers: asAdmin })).status, 200);
  assert.equal((await call("GET", "/v1/admin/pending", { headers: client })).status, 401);
});

test("the root token is not accepted as a client, nor a client token as root", async () => {
  await call("PUT", "/v1/admin/clients/tablet", { headers: asAdmin, body: JSON.stringify({ token_sha256: sha("t") }) });
  assert.equal((await call("GET", "/v1/admin/pending", { headers: as("tablet", ADMIN) })).status, 401);
  assert.equal((await call("GET", "/v1/admin/pending", { headers: { Authorization: "Bearer t" } })).status, 401);
  assert.equal((await call("GET", "/v1/admin/pending", { headers: as("ghost", "t") })).status, 401);
});

test("a revoked phone can no longer upload", async () => {
  assert.equal((await upload("audio")).status, 200);
  assert.equal((await call("DELETE", "/v1/admin/devices/phone1", { headers: asAdmin })).status, 200);
  assert.equal((await upload("more", "/v1/chunks/1700000000/000002/audio.wav")).status, 401);
});

test("complete accepts the phone's own format, an object of names to checksums", async () => {
  await upload("audio");
  await upload("t,x\n", "/v1/chunks/1700000000/000001/motion.csv");
  const files = { "audio.wav": sha("audio"), "motion.csv": sha("t,x\n") };
  const response = await call("POST", `/v1/chunks/${chunkPath}/complete`, {
    headers: asPhone(), body: JSON.stringify({ files }) });
  assert.equal(response.status, 200);
  assert.deepEqual((await response.json()).files, files);
  assert.ok(env.CHUNKS.objects.has(`pending/phone1/${chunkPath}`));
});

test("complete refuses a file list that is neither a list nor an object", async () => {
  for (const files of [null, 7, "audio.wav"]) {
    const response = await call("POST", `/v1/chunks/${chunkPath}/complete`, {
      headers: asPhone(), body: JSON.stringify({ files }) });
    assert.equal(response.status, 400, JSON.stringify(files));
  }
  assert.equal((await call("POST", `/v1/chunks/${chunkPath}/complete`, { headers: asPhone(), body: "{}" })).status, 400);
});

test("an administrator lists the registered phones with their accounts", async () => {
  await call("PUT", "/v1/admin/devices/phone1", { headers: asAdmin, body: JSON.stringify({ account: "owner", token_sha256: sha(TOKEN) }) });
  await call("PUT", "/v1/admin/devices/phone2", { headers: asAdmin, body: JSON.stringify({ account: "family", token_sha256: sha("x") }) });
  // A record from before the account was kept as metadata is still listed with its account.
  env.CHUNKS.objects.set("_devices/old", { bytes: Buffer.from(JSON.stringify({ account: "legacy", token_sha256: sha("y") })), customMetadata: {} });
  const listed = await (await call("GET", "/v1/admin/devices", { headers: asAdmin })).json();
  const byId = Object.fromEntries(listed.devices.map((d) => [d.id, d.account]));
  assert.equal(byId.phone1, "owner");
  assert.equal(byId.phone2, "family");
  assert.equal(byId.old, "legacy");
  assert.equal((await call("GET", "/v1/admin/devices", { headers: asPhone() })).status, 401);
  assert.equal((await call("POST", "/v1/admin/devices", { headers: asAdmin })).status, 405);
});

test("a pending chunk says when it was sealed", async () => {
  env.CHUNKS.objects.set("pending/phone1/1/000001", { bytes: Buffer.alloc(0), customMetadata: { files: "{}" } });
  const listed = await (await call("GET", "/v1/admin/pending", { headers: asAdmin })).json();
  assert.equal(listed.chunks[0].sealed_at, 1_700_000_000_000);
});

test("screenshot containers are accepted file names", async () => {
  const body = "jpegs";
  assert.equal((await upload(body, "/v1/chunks/1700000000/000001/screens.bin")).status, 200);
});
