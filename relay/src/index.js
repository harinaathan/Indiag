// Indiag relay: stores encrypted chunks from paired phones until a collector fetches them.
// It follows the laptop server's rules: raw data is never modified, and a repeat upload must
// be identical. The full protocol is in docs/05-relay-protocol.md.
//
// Phones (X-Device-Id and "Authorization: Bearer <token>"):
//   PUT  /v1/chunks/<session>/<chunk>/<name>    store one file (X-SHA256 required)
//   POST /v1/chunks/<session>/<chunk>/complete  list the files held, seal the chunk
//   PUT  /v1/events                             replace the event log
//
// Administrators: the root secret (ADMIN_TOKEN) or a registered client (X-Admin-Id and its
// own token, revocable). Only token hashes are stored.
//   PUT    /v1/admin/devices/<id>               register a phone (replaces its token)
//   DELETE /v1/admin/devices/<id>               revoke a phone
//   GET    /v1/admin/devices                    registered phones and their accounts
//   GET    /v1/admin/pending                    sealed chunks waiting to be collected
//   GET    /v1/admin/chunks/<device>/<session>/<chunk>/<name>   download one file
//   DELETE /v1/admin/chunks/<device>/<session>/<chunk>          delete a collected chunk
// Root only:
//   PUT    /v1/admin/clients/<id>               register an administrator client
//   DELETE /v1/admin/clients/<id>               revoke it

const MAX_BODY = 64 * 1024 * 1024;
const MAX_FILES = 12; // keeps a chunk's file list inside R2's limit for object metadata
const PAGE = 100;
const NAME = /^[A-Za-z0-9_-]{1,64}$/;
const SHA256 = /^[0-9a-f]{64}$/;
const FILE = "[a-z_]{1,32}\\.(?:wav|csv|json|bin)";
const FILE_PATH = new RegExp(`^/v1/chunks/(\\d{1,20})/(\\d{6,10})/(${FILE})$`);
const COMPLETE_PATH = /^\/v1\/chunks\/(\d{1,20})\/(\d{6,10})\/complete$/;
const ADMIN = /^\/v1\/admin\/(devices|clients)\/([A-Za-z0-9_-]{1,64})$/;
const ADMIN_FILE = new RegExp(
  `^/v1/admin/chunks/([A-Za-z0-9_-]{1,64})/(\\d{1,20})/(\\d{6,10})/(${FILE})$`);
const ADMIN_CHUNK = /^\/v1\/admin\/chunks\/([A-Za-z0-9_-]{1,64})\/(\d{1,20})\/(\d{6,10})$/;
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

/** True if the token matches the hash stored in the record at key. */
async function tokenMatches(env, key, token) {
  const stored = await env.CHUNKS.get(key);
  const presented = await sha256Hex(token);
  // A missing record is compared against a dummy so that it takes as long as a present one.
  const expected = stored ? (await stored.json()).token_sha256 : "0".repeat(64);
  return sameSecret(presented, expected) && Boolean(stored);
}

/** The device ID if the request carries a registered device's token, otherwise null. */
async function authenticate(request, env) {
  const id = request.headers.get("X-Device-Id") ?? "";
  if (!NAME.test(id)) return null;
  return (await tokenMatches(env, `_devices/${id}`, bearer(request))) ? id : null;
}

/** "root" for the ADMIN_TOKEN secret, "client" for a registered client, otherwise null. */
async function authenticateAdmin(request, env) {
  const id = request.headers.get("X-Admin-Id");
  if (id === null) {
    if (!env.ADMIN_TOKEN) return null;
    const same = sameSecret(await sha256Hex(bearer(request)), await sha256Hex(env.ADMIN_TOKEN));
    return same ? "root" : null;
  }
  if (!NAME.test(id)) return null;
  return (await tokenMatches(env, `_admins/${id}`, bearer(request))) ? "client" : null;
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
  if (declaredLength(request) === null) return reply(400);
  let names;
  try {
    // The phone sends an object of file name to checksum; a plain list of names is accepted too.
    const { files } = await request.json();
    if (typeof files !== "object" || files === null) throw new TypeError("files");
    names = Array.isArray(files) ? files : Object.keys(files);
  } catch {
    return reply(400);
  }
  if (names.length > MAX_FILES) return reply(400);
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
    // The marker is what a collector lists: it exists only once the whole chunk is stored.
    await env.CHUNKS.put(`pending/${device}/${session}/${chunk}`, "", {
      customMetadata: { files: JSON.stringify(stored) },
    });
  }
  return reply(200, { files: stored });
}

async function registerRecord(request, env, key, extra) {
  let record;
  try {
    record = await request.json();
  } catch {
    return reply(400);
  }
  if (!SHA256.test(record?.token_sha256 ?? "")) return reply(400);
  const stored = { token_sha256: record.token_sha256 };
  if (extra) {
    if (!NAME.test(record?.account ?? "")) return reply(400);
    stored.account = record.account;
  }
  // Registering again replaces the token, as re-pairing does on the laptop server.
  // The account is also kept as object metadata, so a listing can show it without opening every record.
  await env.CHUNKS.put(key, JSON.stringify(stored), extra ? { customMetadata: { account: stored.account } } : undefined);
  return reply(200);
}

/** Deletes every object under a prefix, then returns how many there were. */
async function deleteAll(env, prefix) {
  let count = 0;
  let cursor;
  do {
    const page = await env.CHUNKS.list({ prefix, cursor, limit: 1000 });
    const keys = page.objects.map((object) => object.key);
    if (keys.length) await env.CHUNKS.delete(keys);
    count += keys.length;
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
  return count;
}

async function pending(env, url) {
  const cursor = url.searchParams.get("cursor") || undefined;
  const page = await env.CHUNKS.list({
    prefix: "pending/", cursor, limit: PAGE, include: ["customMetadata"],
  });
  const chunks = page.objects.map((object) => {
    const [, device, session, chunk] = object.key.split("/");
    // sealed_at: when the last file of the chunk arrived, so a collector can tell how long it waited.
    return { device, session, chunk, files: JSON.parse(object.customMetadata?.files ?? "{}"), sealed_at: object.uploaded ? new Date(object.uploaded).getTime() : null };
  });
  return reply(200, { chunks, cursor: page.truncated ? page.cursor : null });
}

async function devices(env) {
  const out = [];
  let cursor;
  do {
    const page = await env.CHUNKS.list({ prefix: "_devices/", cursor, limit: 1000, include: ["customMetadata"] });
    for (const object of page.objects) {
      let account = object.customMetadata?.account;
      if (account === undefined) {
        // Registered before the metadata was kept: read the record itself.
        account = (await (await env.CHUNKS.get(object.key))?.json())?.account;
      }
      out.push({ id: object.key.slice("_devices/".length), account: account ?? null });
    }
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
  return reply(200, { devices: out });
}

async function download(env, match) {
  const [, device, session, chunk, name] = match;
  const object = await env.CHUNKS.get(`chunks/${device}/${session}/${chunk}/${name}`);
  if (!object) return reply(404);
  return new Response(object.body, {
    headers: {
      "Content-Type": "application/octet-stream",
      "Content-Length": String(object.size),
      "X-SHA256": object.customMetadata?.sha256 ?? "",
    },
  });
}

async function adminRequest(request, env, pathname, url) {
  const kind = await authenticateAdmin(request, env);
  if (kind === null) return reply(401);
  const { method } = request;

  const record = ADMIN.exec(pathname);
  if (record) {
    const [, collection, id] = record;
    if (collection === "clients" && kind !== "root") return reply(401);
    const key = `${collection === "clients" ? "_admins" : "_devices"}/${id}`;
    if (method === "PUT") return registerRecord(request, env, key, collection === "devices");
    if (method === "DELETE") {
      await env.CHUNKS.delete(key);
      return reply(200);
    }
    return reply(405);
  }
  if (pathname === "/v1/admin/devices") {
    return method === "GET" ? devices(env) : reply(405);
  }
  if (pathname === "/v1/admin/pending") {
    return method === "GET" ? pending(env, url) : reply(405);
  }
  const file = ADMIN_FILE.exec(pathname);
  if (file) return method === "GET" ? download(env, file) : reply(405);

  const chunk = ADMIN_CHUNK.exec(pathname);
  if (chunk) {
    if (method !== "DELETE") return reply(405);
    const [, device, session, sequence] = chunk;
    const removed = await deleteAll(env, `chunks/${device}/${session}/${sequence}/`);
    // The marker goes last: an interrupted delete leaves the chunk listed, and a repeat
    // finishes the job, so no data is ever left unlisted.
    await env.CHUNKS.delete(`pending/${device}/${session}/${sequence}`);
    return reply(200, { removed });
  }
  return reply(404);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const { pathname } = url;

    if (pathname === "/v1/health" && request.method === "GET") {
      await env.CHUNKS.list({ limit: 1 });
      return reply(200, { ok: true });
    }
    if (pathname.startsWith("/v1/admin/")) return adminRequest(request, env, pathname, url);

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
