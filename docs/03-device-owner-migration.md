# Device owner migration plan

Goal: make Indiag the device owner on the daily phone without a factory reset, and end with every
app and account working as before.

**Do not start step 4 until every earlier box is ticked.**

## 1. Rehearse (no change to the phone)

- [x] Indiag build exists, with a command to give up ownership.
- [x] On the emulator: set device owner, record after a restart, then remove ownership.
- [ ] IT team confirms that work accounts may be added on a managed phone.

## 2. Inventory

With the phone connected:

```
python tools/phone_inventory.py snapshot data/inventory/before.json
```

This lists users, installed and disabled apps, accounts, and default keyboard, assistant,
accessibility and notification access. The file contains account names and stays on the laptop.

It does **not** capture passwords, app data, saved Wi-Fi, wallet cards or files.

## 3. Back up and check access

For every account in the inventory:

- [ ] Password known.
- [ ] Second factor works **without** this phone's copy of the account (backup codes or another device).
- [ ] Data is synced or exported (contacts, calendar, notes, photos).

And for the phone:

- [ ] Photos and files copied to the laptop.
- [ ] WhatsApp, Telegram and other chat backups made and dated today.
- [ ] Authenticator codes exported or transferred.
- [ ] Wallet cards, banking and UPI apps listed for re-enrolment.

## 4. Provision

1. Remove every account (Settings → Accounts).
2. Install Indiag and assign ownership (wait until any first-boot setup has finished):

```
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb shell dpm set-device-owner com.indiag.sensor/.AdminReceiver
adb shell dpm list-owners
adb shell dumpsys deviceidle whitelist +com.indiag.sensor
```

3. If the ownership command is refused, stop, add the accounts back and record the message.
4. Pair with the server, then tell the app which Bluetooth device is the car:

```
python server/indiag_server.py serve --host 0.0.0.0
python tools/pair.py --account <name> --url https://<laptop address>:8443
adb shell am broadcast -n com.indiag.sensor/.ControlReceiver -a com.indiag.sensor.BONDED
adb shell am broadcast -n com.indiag.sensor/.ControlReceiver -a com.indiag.sensor.CAR --es address <AA:BB:CC:DD:EE:FF>
```

Without a configured car, nothing is recorded.

## 5. Restore and verify

1. Add each account back and let it sync.
2. Compare:

```
python tools/phone_inventory.py snapshot data/inventory/after.json
python tools/phone_inventory.py compare data/inventory/before.json data/inventory/after.json
```

The only expected difference is the added Indiag app.

- [ ] Each account signs in and syncs.
- [ ] Banking, UPI and work apps open and work.
- [ ] Contacts, calendar, chats and photos are present.
- [ ] Android Auto behaves as before.

## Rollback

```
adb shell am broadcast -n com.indiag.sensor/.ControlReceiver -a com.indiag.sensor.RELEASE
adb uninstall com.indiag.sensor
```

Verified on the emulator. Do this before uninstalling; a device owner cannot be uninstalled.
