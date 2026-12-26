"""Snapshot the phone's apps, accounts and key settings, and compare two snapshots.

Read-only on the phone. Snapshots contain account names, so they are written under
data/ (ignored by Git).

    python tools/phone_inventory.py snapshot data/inventory/before.json
    python tools/phone_inventory.py compare data/inventory/before.json data/inventory/after.json
"""
import argparse
import json
import pathlib
import re
import subprocess
import sys

ACCOUNT = re.compile(r"Account \{name=(.*?), type=([^}]+)\}")
SETTINGS = (
    "default_input_method",
    "assistant",
    "enabled_accessibility_services",
    "enabled_notification_listeners",
)
SECTIONS = ("users", "user_apps", "disabled_apps", "accounts")


def parse_packages(text):
    return sorted(line[len("package:"):].strip()
                  for line in text.splitlines() if line.startswith("package:"))


def parse_accounts(text):
    return sorted({f"{kind}: {name}" for name, kind in ACCOUNT.findall(text)})


def parse_users(text):
    return sorted(line.strip() for line in text.splitlines() if "UserInfo{" in line)


def adb(serial, *args):
    command = ["adb"] + (["-s", serial] if serial else []) + ["shell", *args]
    return subprocess.run(command, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", check=True).stdout


def snapshot(run):
    return {
        "users": parse_users(run("pm", "list", "users")),
        "user_apps": parse_packages(run("pm", "list", "packages", "-3")),
        "disabled_apps": parse_packages(run("pm", "list", "packages", "-d")),
        "accounts": parse_accounts(run("dumpsys", "account")),
        "settings": {key: run("settings", "get", "secure", key).strip()
                     for key in SETTINGS},
    }


def compare(before, after):
    """Return one line for every difference between two snapshots."""
    lines = []
    for section in SECTIONS:
        old, new = set(before[section]), set(after[section])
        lines += [f"{section}: missing {item}" for item in sorted(old - new)]
        lines += [f"{section}: added {item}" for item in sorted(new - old)]
    for key, value in before["settings"].items():
        if after["settings"].get(key) != value:
            lines.append(f"settings: {key} changed")
    return lines


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("-s", "--serial", help="adb device serial")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("snapshot").add_argument("out", type=pathlib.Path)
    comparison = sub.add_parser("compare")
    comparison.add_argument("before", type=pathlib.Path)
    comparison.add_argument("after", type=pathlib.Path)
    args = parser.parse_args()

    if args.command == "snapshot":
        if args.out.exists():
            sys.exit(f"{args.out} exists; choose a new name")
        data = snapshot(lambda *a: adb(args.serial, *a))
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(data, indent=2), encoding="utf-8")
        print(", ".join(f"{len(data[s])} {s}" for s in SECTIONS))
        return 0

    before, after = (json.loads(p.read_text(encoding="utf-8"))
                     for p in (args.before, args.after))
    differences = compare(before, after)
    print("\n".join(differences) or "No differences.")
    return 1 if differences else 0


if __name__ == "__main__":
    sys.exit(main())
