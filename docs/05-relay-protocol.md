# Relay protocol

Phones upload from networks the laptop cannot be reached on. They send chunks to the relay (a
Cloudflare Worker in `relay/` with a private R2 bucket), and an administrator client collects them.
The relay is untrusted for content: it holds ciphertext only.

```
sensor phone ──encrypt──▶ relay (Worker + R2) ◀──collect, decrypt, delete── administrator client
```

## Roles and credentials

| Role | Identifies itself with | Can |
|---|---|---|
| Sensor phone | `X-Device-Id` and `Authorization: Bearer <token>` | Upload its own chunks and event log |
| Administrator client | `X-Admin-Id` and `Authorization: Bearer <token>` | Register and revoke phones, list, download and delete chunks |
| Root | `Authorization: Bearer <ADMIN_TOKEN>` (a Worker secret) | Everything above, and register or revoke administrator clients |

Only SHA-256 hashes of tokens are stored. The root secret belongs in a password manager, not on the
administrator's phone: give the phone its own client credential, which can be revoked.

## Endpoints

Chunk files are named `audio.wav`, `motion.csv` and so on; `<session>` is digits and `<chunk>` is 6 to 10 digits.

**Sensor phone**

| Request | Meaning |
|---|---|
| `PUT /v1/chunks/<session>/<chunk>/<name>` | Store one file. `X-SHA256` (hex of the bytes sent) and `Content-Length` are required. 200 stored or identical repeat, 409 different content under the same name, 422 checksum wrong. |
| `POST /v1/chunks/<session>/<chunk>/complete` | Body `{"files": [...]}` (at most 12). Returns the stored hashes. When every listed file is held, the chunk is sealed and becomes visible to collectors. |
| `PUT /v1/events` | Replace the phone's event log. |

`manifest.json` cannot be uploaded by a phone; the relay writes it.

**Administrator client**

| Request | Meaning |
|---|---|
| `GET /v1/admin/pending?cursor=` | Sealed chunks: `{"chunks": [{device, session, chunk, files: {name: sha256}}], "cursor": null or string}`. 100 per page. |
| `GET /v1/admin/chunks/<device>/<session>/<chunk>/<name>` | The stored bytes, with `X-SHA256`. |
| `DELETE /v1/admin/chunks/<device>/<session>/<chunk>` | Remove the chunk's files and its pending entry. Repeating it is harmless. |
| `PUT /v1/admin/devices/<id>` | Register a phone: `{"account", "token_sha256"}`. Replaces any earlier token. |
| `DELETE /v1/admin/devices/<id>` | Revoke a phone: its next upload is refused. |

**Root only:** `PUT` and `DELETE /v1/admin/clients/<id>` (`{"token_sha256"}`).

## Encrypted files

Every uploaded file is an envelope, version 1:

```
"IND1" | wrapped key length (2 bytes, big endian) | wrapped key | nonce (12 bytes) | ciphertext | tag (16 bytes)
```

- A fresh AES-256 key per file, wrapped with the administrator's RSA public key (at least 2048 bits) using
  RSA-OAEP with SHA-256 and MGF1 with SHA-256.
- AES-256-GCM, with the bytes before the ciphertext (magic, length, wrapped key, nonce) as associated data, so the
  header cannot be altered undetected.
- `X-SHA256` and the manifest hash the **encrypted** bytes. File names stay readable, so the relay sees which
  kinds of file exist and how large they are, but not their contents.
- A phone seals a file once and reuses the sealed copy on a retry, because the relay refuses a different file under
  the same name.

`tools/make_envelope_vector.py` makes a sample with an independent implementation. The phone's tests decrypt it.

## Collecting

For each pending chunk, an administrator client should:

1. Download every file listed and check each against the hash in the listing.
2. Decrypt, and store the plaintext durably.
3. Only then `DELETE` the chunk.

Treat a `404` on download as "already collected, finish deleting". If a phone's acknowledgement was lost and it
uploads a chunk again after it was deleted, the chunk reappears under the same device, session and chunk numbers,
so keep a record of what was collected and skip repeats.

## Keys

The administrator's private key is the only thing that can read recordings. The chosen custody is the administrator's
phone alone, ideally as a non-exportable Android Keystore key. **There is no backup: if that phone is lost, every
recording still on the relay and every one already collected only in encrypted form is unreadable.** Collected
plaintext should be backed up separately. The Keystore key needs RSA-OAEP with SHA-256 and MGF1 SHA-256 (Android 14
and later allow the MGF1 digest to be set).

The public key goes to each phone at pairing (`tools/pair.py --recipient-key`). It must not come from the relay,
which could otherwise substitute its own.

## Not yet built

- The administrator app itself
- Per-device storage limits, and the bucket's expiry rule for chunks nobody collects

## Verified

- Files sealed by the phone on an Android 17 (API 37) emulator, pairing with a test key, were decrypted by the
  Python reference implementation: 15 files, every GCM tag valid. So Android's own crypto provider and the
  reference agree on RSA-OAEP with SHA-256 and MGF1 SHA-256 (2026-12-27). Not yet tried on the Samsung phone.
