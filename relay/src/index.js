// Indiag relay: stores encrypted chunks from paired phones until the laptop collects them.
// It follows the laptop server's rules: raw data is never modified, and a repeat upload must
// be identical.
//
//   PUT  /v1/chunks/<session>/<chunk>/<name>   phone: store one file (X-SHA256 required)
//   POST /v1/chunks/<session>/<chunk>/complete phone: list the files held, write the manifest
//   PUT  /v1/events                            phone: replace the event log
//   PUT  /v1/admin/devices/<id>                laptop: register a device (admin token)
//
// Phones authenticate with X-Device-Id and "Authorization: Bearer <token>". Only the token's
// SHA-256 is stored. The admin token is the ADMIN_TOKEN secret and never leaves the laptop.

const MAX_BODY = 64 * 1024 * 1024;
const NAME = /^[A-Za-z0-9_-]{1,64}$/;
const SHA256 = /^[0-9a-f]{64}$/;
const FILE_PATH = /^\/v1\/chunks\/(\d{1,20})\/(\d{6,10})\/([a-z_]{1,32}\.(?:wav|csv|json))$/;
const COMPLETE_PATH = /^\/v1\/chunks\/(\d{1,20})\/(\d{6,10})\/complete$/;
const DEVICE_PATH = /^\/v1\/admin\/devices\/([A-Za-z0-9_-]{1,64})$/;
// The relay writes this itself, so a phone must not be able to upload one.
const RESERVED = "manifest.json";

const encoder = new TextEncoder();

function reply(status, body) {
  return new Response(JSON.stringify(body ?? {}), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest("SHA-256", encoder.encode(text));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Compare two strings without stopping at the first difference. */
function sameSecret(a, b) {
  const x = encoder.encode(a);
  const y = encoder.encode(b);
  if (x.length !== y.length) return false;
  let difference = 0;
  for (let i = 0; i < x.length; i++) difference |= x[i] ^ y[i];
  return difference === 0;
}

function bearer(request) {
  const header = request.headers.get("Authorization") ?? "";
  return header.startsWith("Bearer ") ? header.slice(7) : "";
}

/** The device ID if the request carries a registered device's token, otherwise null. */
async function authenticate(request, env) {
  const id = request.headers.get("X-Device-Id") ?? "";
  if (!NAME.test(id)) return null;
  const stored = await env.CHUNKS.get(`_devices/${id}`);
  const presented = await sha256Hex(bearer(request));
  // An unknown device is compared against a dummy so that it takes as long as a known one.
  const expected = stored ? (await stored.json()).token_sha256 : "0".repeat(64);
  return sameSecret(presented, expected) && stored ? id : null;
}

async function isAdmin(request, env) {
  if (!env.ADMIN_TOKEN) return false;
  return sameSecret(await sha256Hex(bearer(request)), await sha256Hex(env.ADMIN_TOKEN));
}

/** The body length the client declared, or null if it is missing or too large. */
function declaredLength(request) {
  const text = request.headers.get("Content-Length") ?? "";
  if (!/^\d{1,10}$/.test(text)) return null;
  const length = Number(text);
  return length <= MAX_BODY ? length : null;
}

async function putIfAbsent(env, key, body, sha) {
  try {
    return await env.CHUNKS.put(key, body, {
      sha256: sha, // R2 refuses the upload if the bytes do not hash to this
      customMetadata: { sha256: sha },
      onlyIf: { etagDoesNotMatch: "*" }, // atomic: do nothing if the object already exists
    });
  } catch (error) {
    if (/checksum|digest|sha-?256/i.test(String(error?.message))) return "mismatch";
    throw error;
  }
}

async function storeFile(request, env, device, match) {
  if (declaredLength(request) === null) return reply(400);
  const sha = request.headers.get("X-SHA256") ?? "";
  if (!SHA256.test(sha)) return reply(422);
  const [, session, chunk, name] = match;
  if (name === RESERVED) return reply(404);

  const key = `chunks/${device}/${session}/${chunk}/${name}`;
  const stored = await putIfAbsent(env, key, request.body, sha);
  if (stored === "mismatch") return reply(422);
  if (stored !== null) return reply(200);

  // Already there: a repeat is fine only if it is identical.
  const existing = await env.CHUNKS.head(key);
  return reply(existing?.customMetadata?.sha256 === sha ? 200 : 409);
}

async function completeChunk(request, env, device, match) {
  const length = declaredLength(request);
  if (length === null) return reply(400);
  let names;
  try {
    names = [...(await request.json()).files];
  } catch {
    return reply(400);
  }
  const [, session, chunk] = match;
  const stored = {};
  for (const name of names) {
    if (typeof name !== "string" || !FILE_PATH.test(`/v1/chunks/0/000000/${name}`)) {
      return reply(400);
    }
    const object = await env.CHUNKS.head(`chunks/${device}/${session}/${chunk}/${name}`);
    if (object) stored[name] = object.customMetadata?.sha256;
  }
  if (names.length && Object.keys(stored).length === names.length) {
    await env.CHUNKS.put(`chunks/${device}/${session}/${chunk}/${RESERVED}`, JSON.stringify(stored));
  }
  return reply(200, { files: stored });
}

async function registerDevice(request, env, id) {
  let record;
  try {
    record = await request.json();
  } catch {
    return reply(400);
  }
  if (!NAME.test(record?.account ?? "") || !SHA256.test(record?.token_sha256 ?? "")) {
    return reply(400);
  }
  // Registering again replaces the token, as re-pairing does on the laptop server.
  await env.CHUNKS.put(
    `_devices/${id}`,
    JSON.stringify({ account: record.account, token_sha256: record.token_sha256 }),
  );
  return reply(200);
}

export default {
  async fetch(request, env) {
    const { pathname } = new URL(request.url);

    if (pathname === "/v1/health" && request.method === "GET") {
      await env.CHUNKS.list({ limit: 1 });
      return reply(200, { ok: true });
    }

    const deviceMatch = DEVICE_PATH.exec(pathname);
    if (deviceMatch) {
      if (request.method !== "PUT") return reply(405);
      if (!(await isAdmin(request, env))) return reply(401);
      return registerDevice(request, env, deviceMatch[1]);
    }

    const device = await authenticate(request, env);
    if (device === null) return reply(401);

    if (request.method === "PUT") {
      if (pathname === "/v1/events") {
        if (declaredLength(request) === null) return reply(400);
        await env.CHUNKS.put(`events/${device}.log`, request.body);
        return reply(200);
      }
      const match = FILE_PATH.exec(pathname);
      return match ? storeFile(request, env, device, match) : reply(404);
    }
    if (request.method === "POST") {
      const match = COMPLETE_PATH.exec(pathname);
      return match ? completeChunk(request, env, device, match) : reply(400);
    }
    return reply(405);
  },
};
