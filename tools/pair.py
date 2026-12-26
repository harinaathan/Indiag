"""Pair the phone connected over ADB with the server's data folder.

    python tools/pair.py --account NAME --url https://LAPTOP:8443 [-s SERIAL]
"""
import argparse
import pathlib
import re
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "server"))
import indiag_server  # noqa: E402

RECEIVER = "com.indiag.sensor/.ControlReceiver"


def broadcast(serial, action, **extras):
    command = ["adb"] + (["-s", serial] if serial else []) + [
        "shell", "am", "broadcast", "-n", RECEIVER, "-a", f"com.indiag.sensor.{action}"]
    for key, value in extras.items():
        command += ["--es", key, value]
    output = subprocess.run(command, capture_output=True, text=True, check=True).stdout
    match = re.search(r'data="([^"]*)"', output)
    if not match:
        sys.exit(f"the app did not answer {action}; is it installed?")
    return match.group(1)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--account", required=True)
    parser.add_argument("--url", required=True, help="how the phone reaches the server")
    parser.add_argument("--data", type=pathlib.Path, default=pathlib.Path("data/server"))
    parser.add_argument("-s", "--serial")
    args = parser.parse_args()
    if not re.fullmatch(r"https://[A-Za-z0-9.\-]+(:\d+)?", args.url):
        sys.exit("--url must look like https://192.168.1.10:8443")

    fingerprint = indiag_server.certificate(args.data)[2]
    device_id = broadcast(args.serial, "ID")
    token = indiag_server.register(args.data, args.account, device_id)
    result = broadcast(args.serial, "PAIR", url=args.url, token=token, fingerprint=fingerprint)
    print(f"{result}: device {device_id} -> account {args.account}")
    return 0 if result == "paired" else 1


if __name__ == "__main__":
    sys.exit(main())
