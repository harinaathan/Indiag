import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { beforeEach, test } from "node:test";
import worker from "../src/index.js";

/** Just enough of an R2 bucket for the Worker: put with sha256 and onlyIf, head, get, list. */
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
    return object ? { json: async () => JSON.parse(object.bytes.toString()) } : null;
  }

  async list() {
    return { objects: [] };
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
