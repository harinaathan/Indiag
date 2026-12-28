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
| `POST /v1/chunks/<session>/<chunk>/complete` | Body `{"files": {name: sha256, ...}}`, as the phone sends it (a plain list of names also works), at most 12 files. Returns the stored hashes. When every listed file is held, the chunk is sealed and becomes visible to collectors. |
| `PUT /v1/events` | Replace the phone's event log. |

`manifest.json` cannot be uploaded by a phone; the relay writes it.

**Administrator client**

| Request | Meaning |
|---|---|
| `GET /v1/admin/pending?cursor=` | Sealed chunks: `{"chunks": [{device, session, chunk, files: {name: sha256}, sealed_at}], "cursor": null or string}`. 100 per page. |
| `GET /v1/admin/chunks/<device>/<session>/<chunk>/<name>` | The stored bytes, with `X-SHA256`. |
| `DELETE /v1/admin/chunks/<device>/<session>/<chunk>` | Remove the chunk's files and its pending entry. Repeating it is harmless. |
| `GET /v1/admin/devices` | Registered phones: `{"devices": [{id, account}]}`, so the admin phone can place a new phone under its account. |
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

The administrator's private key is the only thing that can read recordings. It is made inside the administrator
phone's Android Keystore (RSA 3072, OAEP with SHA-256 and MGF1 SHA-256) and cannot be read out of it.
**There is no backup: if that phone is lost, every recording still on the relay, and every one already collected,
is unreadable.** The app keeps collected recordings only on that phone.

The public key goes to each sensor phone at pairing (`tools/pair.py --recipient-key`, with the file that
`tools/setup_admin.py` wrote). It must not come from the relay, which could otherwise substitute its own.

A sensor phone seals each chunk for the key it was paired with. Pairing it with a different key makes it seal
afresh, but chunks that were already part-uploaded under the old key stay on the relay and refuse a different
file under the same name. Discard those with `DELETE /v1/admin/chunks/...` before the phone retries.

## The administrator app

- `tools/setup_admin.py` gives the app its own relay credential (never the root secret), registers it with the
  relay, and saves the app's public key for pairing. That is all the laptop does.
- The app collects every fifteen minutes when there is a network, or on demand. Each chunk is downloaded, checked
  against the relay's hashes, decrypted, stored, and only then deleted from the relay. A chunk it cannot read is
  reported and left on the relay.
- Reports are made on the phone by a Kotlin port of `analysis/analyse.py`, tested to give the same numbers. The
  vehicle (cylinders, idle speed) is entered in the app.

## Verified

- Files sealed by the sensor app on an Android 17 (API 37) emulator decrypt with the Python reference implementation
  (15 files, every tag valid), so Android's own crypto agrees with it on RSA-OAEP with SHA-256 and MGF1 SHA-256.
- The whole chain, on the emulator with a relay running locally: the sensor app records, encrypts and uploads; the
  admin app collects, decrypts with its Keystore key, and makes a report; the relay ends up empty. A report made
  from a synthetic session on the phone is byte-for-byte what the Python makes from the same data.
- That run found two bugs, now fixed: the relay refused the phone's `complete` request (the phone sends an object of
  checksums, not a list), and a sensor phone reused chunks sealed for a previous key.
- Not yet tried on the Samsung phone or against the deployed relay.

## Not yet built

- Per-device storage limits, and the bucket's expiry rule for chunks nobody collects
- A way in the app to discard chunks it cannot read
- Backup of the administrator's key (a deliberate choice, see above)


**Notes.** `sealed_at` is when the relay stored the chunk's last file (epoch ms); the admin phone logs it with the time it stored the chunk in `.latency.csv`. Chunk files may now end in `.bin` (the debug build's screenshots).
