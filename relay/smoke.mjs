// Smoke test against the deployed relay and the real bucket.
//
//   RELAY_URL=https://... ADMIN_TOKEN=... node smoke.mjs
//
// Registers a throwaway device, exercises upload, repeat, conflict and complete, then reports.
// There is no delete endpoint yet, so a few tiny objects stay under chunks/smoketest/.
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
  body: JSON.stringify({ files: ["audio.wav", "motion.csv"] }),
}), 200);
const files = (await complete.json()).files;
const hashesMatch = files?.["audio.wav"] === sha("hello") && files?.["motion.csv"] === sha("t,x");
failed += hashesMatch ? 0 : 1;
console.log(`${hashesMatch ? "ok  " : "FAIL"} complete returns the stored hashes`);

console.log(failed ? `${failed} check(s) failed` : "all checks passed");
process.exit(failed ? 1 : 0);
