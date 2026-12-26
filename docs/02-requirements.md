# Indiag: Requirements

Status: draft v0.1, 2026-12-25. Priority: **M** must, **S** should, **C** could.

## 1. System overview

```
 In the car                                   At home
 ┌──────────────────────────────┐             ┌────────────────────────────────┐
 │ Galaxy M15 (sensor only)     │             │ Laptop (host)                  │
 │  mic, accel, gyro, GNSS      │  chunks     │  ingest + verify               │
 │  optional OBD-II adapter ────┼──over LAN──▶│  raw archive                   │
 │  local queue                 │◀── ack ─────│  FFT / order / event analysis  │
 │  delete after ack            │             │  component mapping + report    │
 └──────────────────────────────┘             └────────────────────────────────┘
```

## 2. Platform constraints (target phone)

Read from the connected device on 2026-12-25: Samsung SM-M156B, Android 16 (API 36), user build,
bootloader locked, not rooted, about 22 GB free. Accelerometer and gyroscope (LSM6DSL) advertise a
500 Hz maximum rate.

"A service close to the core of Android, not an app" is limited by these facts:

| Option | Verdict |
|--------|---------|
| Native system service / system app | Needs root or the manufacturer's signing key. This M15 runs One UI 8.5, and Samsung is reported to have removed bootloader unlocking from One UI 8 onwards. **Rejected.** |
| Installed APK with a background service and no screens | **Chosen.** Sideloaded over ADB. |
| Starting microphone capture automatically from the background or at boot | Blocked for ordinary apps. |
| App is the default voice-interaction (assistant) app | Exempt, but changes assistant behaviour in Android Auto. **Rejected by owner.** |
| Service started once from a visible screen or notification, then kept running; capture triggered by Bluetooth | Needs one tap after each reboot. No reset, no account or assistant change. Not chosen; kept as a fallback. |
| App is device owner | Exempt. Without a reset, all accounts must be removed during provisioning and added back after. **Chosen.** See [migration plan](03-device-owner-migration.md). |

Reference: [Restrictions on starting a foreground service from the background](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).

What "no UI" means here:

- No launcher screens or in-app interface.
- A one-time setup from the laptop or phone settings: install, set as device owner, grant
  permissions, exempt from battery optimisation.
- Android shows its own microphone and location indicators while recording. These cannot be removed
  and should not be.
- A foreground service carries a system notification; leaving notification permission ungranted
  should keep it out of the notification shade (to be confirmed on the device).

## 3. Functional requirements

### 3.1 Capture control

| ID | Pri | Requirement |
|----|-----|-------------|
| FR-01 | M | Capture starts with no user action when the phone is in the vehicle, and stops when it leaves. |
| FR-02 | M | Trigger: connection to the car by Bluetooth or Wi-Fi, either one. Capture stops when both are gone. Fallback: motion / charging heuristic. |
| FR-03 | M | Service recovers by itself after reboot, crash or process kill. |
| FR-04 | M | No recording outside the vehicle. |
| FR-06 | M | The phone travels with the owner, so vibration data is marked usable only while it sits in the car bracket. Other data is flagged and left out of vibration analysis. |
| FR-05 | M | Recording can be paused and resumed without an app screen (mechanism to be decided). |
| FR-07 | M | A configurable list of apps pauses capture while one of them is in the foreground (needs Usage access). Apps running only in the background are not reliably detected. |
| FR-08 | M | Each audio condition has a configurable action: pause audio, mark only, or ignore. Conditions: ringing, phone call, internet call, call screening, media playing, another app recording. |
| FR-09 | M | Pause rules and car Bluetooth / Wi-Fi identifiers are account settings on the server. The phone fetches them when it connects and keeps the last copy otherwise. |
| FR-17 | M | Defaults: ringing and calls pause audio; media playing and another app recording are marked; the app list is empty. An app rule pauses audio only, unless set to pause everything. Vibration and location continue through audio pauses. |
| FR-18 | M | Each pause or mark records its time and the rule that matched. No other app usage is stored. |

### 3.2 Sensing

| ID | Pri | Requirement |
|----|-----|-------------|
| FR-10 | M | 3-axis accelerometer at the highest sustained rate (target 500 Hz, needs `HIGH_SAMPLING_RATE_SENSORS`). Record actual timestamps, not the nominal rate. |
| FR-11 | S | 3-axis gyroscope at the same rate. |
| FR-12 | M | Mono audio, 48 kHz 16-bit, unprocessed source where supported (no noise suppression or gain control), lossless. |
| FR-13 | M | Location, speed, heading and accuracy at 1 Hz or better. |
| FR-14 | M | All streams share one monotonic clock, aligned to within 20 ms, with a UTC anchor. |
| FR-15 | S | Engine RPM, speed, load, throttle and coolant temperature from an OBD-II adapter. |
| FR-16 | M | Each session records phone model, sensor configuration, mount position and app version. |

### 3.3 Chunking, queue and upload

| ID | Pri | Requirement |
|----|-----|-------------|
| FR-20 | M | Data is written as self-contained chunks (default 60 s) with session ID, sequence number and checksum. |
| FR-21 | M | Chunks queue on the phone when the laptop is unreachable and upload later, oldest first. Live streaming is not required. |
| FR-22 | M | A chunk is deleted from the phone **only after** the laptop has stored it durably and returned a matching checksum. |
| FR-23 | M | Uploads are resumable and safe to repeat (no duplicates, no loss). |
| FR-24 | M | Queue on the phone is capped at 2 GB; a lower limit may be configured, never a higher one. When full, the oldest unsent chunk is replaced, and each dropped chunk is logged and reported to the server. |
| FR-25 | M | Upload whenever the laptop is reachable and the measured speed is above a configurable minimum. Reaching it away from home needs a private route such as a VPN (open). |
| FR-26 | M | Transfer is encrypted and the phone and laptop authenticate each other with a paired key. |

### 3.4 Host processing (laptop)

| ID | Pri | Requirement |
|----|-----|-------------|
| FR-30 | M | Receive, verify and archive chunks. Raw data is never modified, and is kept until the owner deletes it. |
| FR-40 | M | The receiving service starts with the laptop. The laptop need not be always on. |
| FR-41 | C | After the proof of concept: remove voices from processed data. Raw data is left intact. |
| FR-31 | M | Segment into operating states: engine off, idle, steady cruise (by speed/gear), acceleration, deceleration. |
| FR-32 | M | Spectra per state: FFT / Welch PSD with peak frequency, amplitude and prominence, for audio and each vibration axis. |
| FR-33 | M | Spectrograms over time, and order tracking where RPM or speed is known. |
| FR-34 | M | Detect idle jolts (S3) in the time domain, with time, strength, axis and matching audio. FFT alone hides sporadic events. |
| FR-35 | M | Compute expected frequencies from the vehicle profile: crank orders, firing order, accessory drives, transmission shafts, driveshaft, wheels and tyres. |
| FR-36 | M | Map each significant peak to candidate components, with confidence and reason. Unmatched and ambiguous peaks are reported as such. |
| FR-37 | S | Tag road-induced vibration using speed and location, and compare repeated runs over the same road segment. |
| FR-38 | M | Compare two sessions or groups (before/after repair, this car/reference car). |
| FR-39 | S | Generate a plain-language report with plots for a technician. |

### 3.5 Accounts and devices

The laptop is the server for the proof of concept.

| ID | Pri | Requirement |
|----|-----|-------------|
| FR-50 | M | The server holds user accounts. Each phone is a sensor hub identified by a device ID that the server maps to one account. |
| FR-51 | M | Vehicle profile, accident history and symptoms are stored per account on the server. They are never stored in the repository or on the phone. |
| FR-52 | M | Uploaded data is filed and analysed under the account of the sending device. Unregistered devices are refused. |
| FR-53 | M | The device ID is generated by the app (not a phone serial or IMEI) and is trusted only together with its paired key. |

## 4. Non-functional requirements

| ID | Pri | Requirement |
|----|-----|-------------|
| NFR-01 | M | No silent data loss: every gap (dropped samples, killed service, missing chunk) is recorded and shown on the laptop. |
| NFR-02 | M | Survives a 2-hour drive with the screen off. |
| NFR-03 | S | Battery use under 10% per hour; no thermal shutdown in a parked, hot cabin (stop capture above a temperature limit). |
| NFR-04 | M | All data stays on the phone and the laptop. No cloud services. |
| NFR-05 | M | Recordings, location history and keys are never committed to the Git repository. |
| NFR-06 | M | Audio captures cabin conversation. Everyone who regularly rides in the car agrees to this; laws on recording others are the owner's to check. |
| NFR-07 | S | Analysis is reproducible from raw data plus a versioned account vehicle profile. |

Data volume estimate: audio about 345 MB per hour uncompressed, motion data under 100 MB per hour.
A 2 GB queue therefore holds about four and a half hours of driving at worst case.

## 5. Measurement procedure

- Mount the phone rigidly, in the same place and orientation every time. A phone in a pocket, bag,
  cup holder or soft seat gives unusable vibration data.
- Capture a repeatable test: cold idle, warm idle (A/C off, then on), neutral vs. in gear while
  stationary (brake held), steady cruise at fixed speeds, and a few accelerations on the same road.
- Phone microphones and mounts colour the signal. Compare like with like (same phone, same spot);
  do not treat amplitudes as calibrated.

## 6. Technology (proposed)

| Part | Choice |
|------|--------|
| Phone service | Kotlin, Android Studio, `minSdk` 34, `targetSdk` 36 |
| Transfer | HTTPS with a pinned certificate and pre-shared token |
| Host | Python: ingest server, NumPy / SciPy analysis, static HTML reports |
| Vehicle profile | Versioned YAML per account on the server |

The emulator can test queueing and upload. It cannot validate sensors, Samsung background limits or
Bluetooth triggering; those need the M15.

## 7. Milestones and acceptance

| # | Milestone | Accepted when |
|---|-----------|---------------|
| M0 | Feasibility spike on the M15 | Service records mic, location and accelerometer after a reboot with the screen never touched, for 30 min screen-off. Actual sensor rate is measured. |
| M1 | Chunk queue and upload | With Wi-Fi off then on, all chunks arrive with matching checksums and the phone queue empties. |
| M2 | Capture trigger | Ten consecutive drives are logged with no manual action. |
| M3 | Spectral analysis | A known test tone and a known shake are recovered within one FFT bin. |
| M4 | Component mapping and report | Idle and cruise sessions of this car produce a ranked candidate list. |

## 8. Open questions

All open questions are collected in [open-questions.md](open-questions.md).
