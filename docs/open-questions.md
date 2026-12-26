# Open questions

Type your answer after **A:**. "Don't know" is a valid answer. Questions marked **(blocks)** hold up
the first prototype or the analysis.

Vehicle, accident and symptom details are not asked here. They belong to each account's [vehicle profile](../config/vehicle-profile.example.yaml) on the server.

## Phone and car setup

**Q20 (blocks).** Is the M15 your daily phone, or can it stay in the car as a dedicated sensor?
A: Daily personal phone. It travels with me, not left in the car.

**Q21 (blocks).** If it is your daily phone, may Indiag replace Google Assistant / Bixby as the default assistant?
A: No. It would change how the assistant behaves in Android Auto. No phone reset either.

**Q22 (blocks).** Do you have a spare Android phone that could be factory reset and dedicated to this?
Model and Android version?
A: No spare phone.

**Q23.** Does the car have Bluetooth, and does the phone connect on every trip?
A: The phone connects to the car by Bluetooth or Wi-Fi. (Every trip: not yet answered)

**Q24.** Where can the phone be mounted rigidly, and is there USB power there?
A: I can prepare a mounting bracket in the car. (USB power: not yet answered)

**Q25.** Can you get an OBD-II adapter?
A:

**Q26.** How should pausing work without an app screen (quick-settings tile, disconnecting Bluetooth,
command from the laptop)?
A:

## Network, laptop and data

**Q27.** Does home Wi-Fi reach the parked car? If not, will the phone come indoors?
A:

**Q28.** Is uploading only at home enough, or is upload over mobile data wanted?
A: Upload whenever the server is reachable and the connection is fast enough.

**Q29.** Is the laptop usually on and on the home network? May a receiving service run on it at startup?
A: The laptop is not always on. The receiving service may start with it.

**Q30.** How long should raw recordings be kept on the laptop?
A: Keep raw recordings until I choose to delete them.

**Q31.** What queue limit on the phone acceptable?
A: 2 GB at most; when full, the oldest data is replaced.

**Q32.** Have other drivers and regular passengers agreed to being recorded?
A: During the proof of concept I will drive alone. Afterwards we will try voice cancellation on processed data; raw data may contain everything.

## Project

**Q33.** Root the phone? (Recommended: no.)
A: No rooting. Device owner only.

**Q34.** May the current documents be committed and pushed to `main` on GitHub?
A: Yes, to a fresh branch. Merge to main only through a pull request that passes CI.

## Added 2026-12-26

**Q35 (blocks).** Confirm device owner mode, which means removing all accounts once and adding them back?
A: Yes, done systematically: inventory installed apps and accounts, and verify everything is restored.

**Q36.** Will your IT team allow the work accounts on a phone that has a device owner?
A:

**Q37.** Is the car link wireless Android Auto, cabled Android Auto, or a hotspot from the car?
A:

**Q39.** To upload away from home, the phone needs a private route to the laptop, such as a VPN. Is that
wanted, and is mobile data use acceptable?
A:

**Q40.** When others use the tool, where will the server run? (The current requirement is no cloud services.)
A:
