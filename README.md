# Indiag

Inertial and acoustic logging for diagnosing vehicle powertrain symptoms. A phone records
vibration, sound and location; a laptop analyses the data.

- [Problem statement](docs/01-problem-statement.md)
- [Requirements](docs/02-requirements.md)
- [Open questions](docs/open-questions.md)
- [Device owner migration](docs/03-device-owner-migration.md)
- [Prototype results](docs/04-prototype-results.md)
- [Relay protocol](docs/05-relay-protocol.md)

## Layout

| Folder | Contents |
|---|---|
| `android/` | Phone service (no screens) |
| `server/` | Receiving server, Python standard library only |
| `relay/` | Cloudflare Worker that holds uploads in a private R2 bucket until an administrator client collects them |
| `analysis/` | Spectra, idle jolts and candidate sources for one session |
| `tools/` | Pairing, phone inventory, repository checks |

Start the server with the laptop: `python server/indiag_server.py serve --host 0.0.0.0`

## Relay

Phones upload from any network, so they send chunks to the relay, not to the laptop. Deploy
with `cd relay && npx wrangler deploy`, then set the admin secret with
`npx wrangler secret put ADMIN_TOKEN`. The secret, the Worker address and the account name
stay out of the repository. `RELAY_URL=... ADMIN_TOKEN=... node relay/smoke.mjs` checks a
deployment against the real bucket.

## Analyse a drive

```
python analysis/analyse.py data/server/accounts/NAME/recordings/DEVICE/SESSION \
    --profile data/accounts/NAME/vehicle-profile.yaml --rpm 850 --out report.md
```

## Contributing

Work on a branch and open a pull request. `main` accepts only pull requests whose CI passes.

Run the checks locally:

```
pip install -r analysis/requirements.txt
python -m unittest discover -s tests
python tools/check_repo.py
cd android && ./gradlew testDebugUnitTest assembleDebug
```
