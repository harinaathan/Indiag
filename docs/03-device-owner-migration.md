# Device owner migration plan

Goal: make Indiag the device owner on the daily phone without a factory reset, and end with every
app and account working as before.

**Do not start step 4 until every earlier box is ticked.**

## 1. Rehearse (no change to the phone)

- [ ] Indiag build exists, marked `testOnly` so ownership can be removed over ADB.
- [ ] On the emulator: set device owner, record after a reboot, then remove ownership.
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
2. Install Indiag and assign ownership:

```
adb install -t indiag.apk
adb shell dpm set-device-owner <package>/.AdminReceiver
adb shell dpm list-owners
```

3. If the command is refused, stop, add the accounts back and record the message.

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
adb shell dpm remove-active-admin <package>/.AdminReceiver
```

This works only for a `testOnly` build. A release build must be able to give up ownership itself.
