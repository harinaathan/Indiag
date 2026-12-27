// Smoke test against the deployed relay and the real bucket.
//
//   RELAY_URL=https://... ADMIN_TOKEN=... node smoke.mjs
//
// Registers a throwaway device and exercises upload, repeat, conflict, complete, collecting,
// deleting and revoking, then removes the device and the test chunk it created.
import { createHash, randomBytes } from "node:crypto";

const url = (process.env.RELAY_URL ?? "").replace(/\/$/, "");
const admin = process.env.ADMIN_TOKEN ?? "";
if (!url.startsWith("https://") || !admin) {
  console.error("set RELAY_URL (https://...) and ADMIN_TOKEN first");
  process.exit(2);
}

// Confirm this is the relay before the admin token is sent anywhere.
try {
  const health = await fetch(url + "/v1/health");
  if (!(health.ok && (await health.json()).ok === true)) throw new Error(`status ${health.status}`);
} catch (error) {
  console.error(`${url} does not look like the relay's workers.dev address (${error.message}). Token not sent.`);
  process.exit(2);
}

const sha = (data) => createHash("sha256").update(data).digest("hex");
const token = randomBytes(24).toString("base64url");
const session = String(Math.floor(Date.now() / 1000));
const phone = { "X-Device-Id": "smoketest", Authorization: `Bearer ${token}` };
let failed = 0;

async function check(label, request, expected) {
  const response = await request;
  const ok = response.status === expected;
  failed += ok ? 0 : 1;
  console.log(`${ok ? "ok  " : "FAIL"} ${label}: ${response.status}${ok ? "" : ` (expected ${expected})`}`);
  return response;
}

const put = (path, body, headers) =>
  fetch(url + path, { method: "PUT", headers, body });
const file = (name, body, sum = sha(body)) =>
  put(`/v1/chunks/${session}/000001/${name}`, body, { ...phone, "X-SHA256": sum });

await check("register device", put("/v1/admin/devices/smoketest",
  JSON.stringify({ account: "smoketest", token_sha256: sha(token) }), { Authorization: `Bearer ${admin}` }), 200);
await check("upload", file("audio.wav", "hello"), 200);
await check("identical repeat", file("audio.wav", "hello"), 200);
await check("different content, same name", file("audio.wav", "changed"), 409);
await check("wrong checksum", file("motion.csv", "t,x", sha("other")), 422);
await check("second file", file("motion.csv", "t,x"), 200);
await check("wrong token", fetch(url + "/v1/events", { method: "PUT", body: "x",
  headers: { "X-Device-Id": "smoketest", Authorization: "Bearer wrong" } }), 401);

const complete = await check("complete", fetch(`${url}/v1/chunks/${session}/000001/complete`, {
  method: "POST",
  headers: phone,
  // The phone sends an object of file name to checksum, so that is what is checked here.
  body: JSON.stringify({ files: { "audio.wav": sha("hello"), "motion.csv": sha("t,x") } }),
}), 200);
const files = (await complete.json()).files;
const hashesMatch = files?.["audio.wav"] === sha("hello") && files?.["motion.csv"] === sha("t,x");
failed += hashesMatch ? 0 : 1;
console.log(`${hashesMatch ? "ok  " : "FAIL"} complete returns the stored hashes`);

// Collecting: list, download, delete, then confirm it is gone.
const root = { Authorization: `Bearer ${admin}` };
const listed = async (headers) => {
  const response = await fetch(`${url}/v1/admin/pending`, { headers });
  return response.status === 200 ? (await response.json()).chunks : null;
};
const ours = (chunks) => chunks?.find((c) => c.device === "smoketest" && c.session === session);

const found = ours(await listed(root));
const listedOk = found?.files?.["audio.wav"] === sha("hello") && found?.files?.["motion.csv"] === sha("t,x");
failed += listedOk ? 0 : 1;
console.log(`${listedOk ? "ok  " : "FAIL"} pending lists the sealed chunk with its hashes`);

const fetched = await check("download", fetch(`${url}/v1/admin/chunks/smoketest/${session}/000001/audio.wav`, { headers: root }), 200);
const downloadOk = (await fetched.text()) === "hello" && fetched.headers.get("X-SHA256") === sha("hello");
failed += downloadOk ? 0 : 1;
console.log(`${downloadOk ? "ok  " : "FAIL"} downloaded bytes and checksum match`);
await check("a phone cannot use the admin endpoints", fetch(`${url}/v1/admin/pending`, { headers: phone }), 401);

const clientToken = randomBytes(24).toString("base64url");
await check("register an administrator client", put("/v1/admin/clients/smoketest-client",
  JSON.stringify({ token_sha256: sha(clientToken) }), root), 200);
const client = { "X-Admin-Id": "smoketest-client", Authorization: `Bearer ${clientToken}` };
await check("client lists pending", fetch(`${url}/v1/admin/pending`, { headers: client }), 200);
await check("revoke the client", fetch(`${url}/v1/admin/clients/smoketest-client`, { method: "DELETE", headers: root }), 200);
await check("revoked client is refused", fetch(`${url}/v1/admin/pending`, { headers: client }), 401);

await check("delete the chunk", fetch(`${url}/v1/admin/chunks/smoketest/${session}/000001`, { method: "DELETE", headers: root }), 200);
await check("delete again", fetch(`${url}/v1/admin/chunks/smoketest/${session}/000001`, { method: "DELETE", headers: root }), 200);
const gone = !ours(await listed(root));
failed += gone ? 0 : 1;
console.log(`${gone ? "ok  " : "FAIL"} the chunk is no longer pending`);
await check("download after delete", fetch(`${url}/v1/admin/chunks/smoketest/${session}/000001/audio.wav`, { headers: root }), 404);

await check("revoke the device", fetch(`${url}/v1/admin/devices/smoketest`, { method: "DELETE", headers: root }), 200);
await check("revoked device is refused", file("audio.wav", "hello"), 401);

console.log(failed ? `${failed} check(s) failed` : "all checks passed");
process.exit(failed ? 1 : 0);
