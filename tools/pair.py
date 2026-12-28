"""Pair the phone connected over ADB, either with this laptop's server or with the relay.

    python tools/pair.py --account NAME --url https://LAPTOP:8443 [-s SERIAL]
    python tools/pair.py --account NAME --relay-url https://RELAY --recipient-key admin.pub [-s SERIAL]

With --relay-url the phone is registered with the relay and given the administrator's public
key, so everything it uploads is encrypted. The relay credential is read from the environment,
never from the command line: INDIAG_ADMIN_TOKEN (the root secret), or INDIAG_ADMIN_ID with
INDIAG_ADMIN_TOKEN holding that client's token.
"""
import argparse
import base64
import hashlib
import json
import os
import pathlib
import re
import secrets
import subprocess
import sys
import urllib.error
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "server"))
import indiag_server  # noqa: E402

RECEIVER = "com.indiag.sensor/.ControlReceiver"
URL = re.compile(r"https://[A-Za-z0-9.\-]+(:\d+)?")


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


def allow_usage_access(serial):
    """Lets the app see which app is in front. A device owner cannot grant this one itself, so it is set here."""
    command = ["adb"] + (["-s", serial] if serial else []) + [
        "shell", "appops", "set", "com.indiag.sensor", "GET_USAGE_STATS", "allow"]
    try:
        subprocess.run(command, capture_output=True, text=True, check=True)
        print("usage access allowed (the foreground app is logged)")
    except (subprocess.CalledProcessError, FileNotFoundError):
        print("could not allow usage access; the foreground app will not be logged. Run: "
              "adb shell appops set com.indiag.sensor GET_USAGE_STATS allow")


def public_key(path):
    """The base64 X.509 SubjectPublicKeyInfo from a PEM file, as the phone expects it."""
    text = pathlib.Path(path).read_text(encoding="ascii").strip()
    match = re.fullmatch(r"-----BEGIN PUBLIC KEY-----\s*([A-Za-z0-9+/=\s]+?)\s*-----END PUBLIC KEY-----", text)
    if not match:
        sys.exit(f"{path} is not a PEM public key (BEGIN PUBLIC KEY)")
    body = "".join(match.group(1).split())
    base64.b64decode(body, validate=True)
    return body


def relay_headers(environ):
    token = environ.get("INDIAG_ADMIN_TOKEN", "")
    if not token:
        sys.exit("set INDIAG_ADMIN_TOKEN (and INDIAG_ADMIN_ID for an administrator client)")
    headers = {"Authorization": f"Bearer {token}"}
    if environ.get("INDIAG_ADMIN_ID"):
        headers["X-Admin-Id"] = environ["INDIAG_ADMIN_ID"]
    return headers


def relay_call(url, method, path, headers, body=None):
    data = json.dumps(body).encode() if body is not None else None
    # Cloudflare refuses Python's own User-Agent before the request reaches the relay (error 1010).
    headers = {"User-Agent": "indiag-tools", **headers}
    request = urllib.request.Request(url + path, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return response.status
    except urllib.error.HTTPError as error:
        return error.code


def pair_relay(args, send=broadcast, environ=os.environ):
    headers = relay_headers(environ)
    recipient = public_key(args.recipient_key)
    device_id = send(args.serial, "ID")
    token = secrets.token_urlsafe(32)
    status = relay_call(args.relay_url, "PUT", f"/v1/admin/devices/{device_id}", headers, {
        "account": args.account,
        "token_sha256": hashlib.sha256(token.encode()).hexdigest()})
    if status != 200:
        sys.exit(f"the relay refused to register the device ({status})")
    result = send(args.serial, "PAIR", url=args.relay_url, token=token, recipient=recipient)
    if result != "paired":
        # Do not leave a registration for a phone that never received its token.
        relay_call(args.relay_url, "DELETE", f"/v1/admin/devices/{device_id}", headers)
    print(f"{result}: device {device_id} -> account {args.account} via relay")
    return 0 if result == "paired" else 1


def pair_laptop(args):
    fingerprint = indiag_server.certificate(args.data)[2]
    device_id = broadcast(args.serial, "ID")
    token = indiag_server.register(args.data, args.account, device_id)
    result = broadcast(args.serial, "PAIR", url=args.url, token=token, fingerprint=fingerprint)
    print(f"{result}: device {device_id} -> account {args.account}")
    return 0 if result == "paired" else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--account", required=True)
    where = parser.add_mutually_exclusive_group(required=True)
    where.add_argument("--url", help="how the phone reaches this laptop's server")
    where.add_argument("--relay-url", help="the relay's address")
    parser.add_argument("--recipient-key", help="administrator's public key (PEM); required with --relay-url")
    parser.add_argument("--data", type=pathlib.Path, default=pathlib.Path("data/server"))
    parser.add_argument("-s", "--serial")
    args = parser.parse_args()

    target = args.relay_url or args.url
    if not URL.fullmatch(target):
        sys.exit("the address must look like https://192.168.1.10:8443 or https://relay.example.com")
    if args.relay_url:
        if not args.recipient_key:
            sys.exit("--relay-url needs --recipient-key, so that recordings are encrypted")
        status = pair_relay(args)
    else:
        status = pair_laptop(args)
    if status == 0:
        allow_usage_access(args.serial)
    return status


if __name__ == "__main__":
    sys.exit(main())
