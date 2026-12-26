# Prototype results

Emulator: Android 17 (API 37), plain AOSP image, 2026-12-27. Indiag set as device owner.

| Check | Result |
|---|---|
| Set device owner (no accounts, first-boot setup finished) | Passed, on plain and Play Store images |
| Recording starts after a cold restart with no interaction | Passed |
| With a lock-screen PIN | Nothing runs until the first unlock, then starts by itself |
| Killed process comes back with a working microphone | Passed |
| Force stop blocked | Passed |
| Offline, then online: chunks uploaded with matching checksums, queue emptied (M1) | Passed |
| Records only while the car device is connected, 90 s grace (simulated Bluetooth) | Passed |
| Give up device ownership from the app (`RELEASE`), then uninstall | Passed |

## Learned

- An app with no screen is "stopped" after installation and gets no boot signal. Send it one
  command (pairing does this) before relying on it.
- A killed process left its chunk unfinished; such chunks are now recovered at the next start.
- Device owner was refused while the emulator was still doing first-boot setup.
- An in-guest `adb reboot` crashed or hung the emulator on the development laptop; cold restarts
  were used instead.

## Not yet verified

- Anything on the physical phone: Samsung battery management, real sensor rates (the emulator
  gives about 100 Hz), real microphone signal, real Bluetooth connect and disconnect.
- A two-hour drive with the screen off (NFR-02).
- Upload over a real network from the phone.
- `dpm remove-active-admin` as a second way to undo device ownership.

## Not built

Car Wi-Fi trigger, engine-vibration confirmation, mounted-only marking, pause rules, the queue
limit and upload speed settings from the server.

## Analysis (M3)

`analysis/analyse.py` recovers a synthetic 20 Hz shake and 440 Hz tone within one frequency bin,
finds one injected jolt, and matches engine orders. It has not been run on a real car recording.
Still missing: order tracking over changing speed, wheel and driveline frequencies, comparison of
two sessions, and plots.
