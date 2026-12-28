# Indiag

Inertial and acoustic logging for diagnosing vehicle powertrain symptoms. A phone records
vibration, sound and location; a laptop analyses the data.

- [Problem statement](docs/01-problem-statement.md)
- [Requirements](docs/02-requirements.md)
- [Open questions](docs/open-questions.md)
- [Device owner migration](docs/03-device-owner-migration.md)
- [Prototype results](docs/04-prototype-results.md)
- [Relay protocol](docs/05-relay-protocol.md)
- [Voice suppression](docs/06-voice-suppression.md)
- [Player on the admin phone](docs/07-player.md)

## Layout

| Folder | Contents |
|---|---|
| `android/app` | Sensor phone service (no screens) |
| `android/admin` | Administrator's phone app: collects from the relay, decrypts, analyses, shows reports |
| `server/` | Receiving server, Python standard library only |
| `relay/` | Cloudflare Worker that holds uploads in a private R2 bucket until an administrator client collects them |
| `analysis/` | Spectra, idle jolts and candidate sources for one session |
| `voice/` | Two-stage voice suppression: detect speech, then attenuate it parametrically |
| `tools/` | Pairing, administrator setup, phone inventory, repository checks |

Start the server with the laptop: `python server/indiag_server.py serve --host 0.0.0.0`

## Relay

Phones upload from any network, so they send chunks to the relay, not to the laptop. Deploy
with `cd relay && npx wrangler deploy`, then set the admin secret with
`npx wrangler secret put ADMIN_TOKEN`. The secret, the Worker address and the account name
stay out of the repository. `RELAY_URL=... ADMIN_TOKEN=... node relay/smoke.mjs` checks a
deployment against the real bucket.

## Administrator phone

The administrator's phone does everything except installation: it collects recordings from the relay,
decrypts them with a key that never leaves the phone, and makes the reports. Install `android/admin` on
it, then, once, from the laptop:

```
export INDIAG_ADMIN_TOKEN=...     # the relay's root secret, from your password manager
python tools/setup_admin.py --relay-url https://RELAY --client-id NAME --out admin.pub
python tools/pair.py --account NAME --relay-url https://RELAY --recipient-key admin.pub   # each sensor phone
```

Enter the number of cylinders and the idle speed in the app. See [the relay protocol](docs/05-relay-protocol.md).

## Analyse a drive on the laptop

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
