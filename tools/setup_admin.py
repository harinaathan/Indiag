"""Set up the administrator's phone over ADB: the laptop's only job besides installing the app.

    python tools/setup_admin.py --relay-url https://RELAY --client-id NAME [--out admin.pub] \
        [--cylinders 4 --idle-rpm 850] [--device-url URL] [-s SERIAL]

It gives the phone a new credential of its own (not the root secret), registers that credential with
the relay, and writes the phone's public key to --out, ready for `tools/pair.py --recipient-key`.
The root secret comes from the environment: INDIAG_ADMIN_TOKEN.
"""
import argparse
import base64
import hashlib
import os
import pathlib
import re
import secrets
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import pair  # noqa: E402

RECEIVER = "com.indiag.admin/.ConfigReceiver"
CLIENT_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
ADDRESS = re.compile(r"(https://[A-Za-z0-9.\-]+(:\d+)?|http://(127\.0\.0\.1|localhost)(:\d+)?)")


def broadcast(serial, action, **extras):
    command = ["adb"] + (["-s", serial] if serial else []) + [
        "shell", "am", "broadcast", "-n", RECEIVER, "-a", f"com.indiag.admin.{action}"]
    for key, value in extras.items():
        command += ["--es", key, value]
    output = subprocess.run(command, capture_output=True, text=True, check=True).stdout
    match = re.search(r'data="([^"]*)"', output)
    if not match:
        sys.exit(f"the admin app did not answer {action}; is it installed?")
    return match.group(1)


def pem(base64_key):
    lines = [base64_key[i:i + 64] for i in range(0, len(base64_key), 64)]
    return "-----BEGIN PUBLIC KEY-----\n" + "\n".join(lines) + "\n-----END PUBLIC KEY-----\n"


def setup(args, send=broadcast, environ=os.environ):
    token = environ.get("INDIAG_ADMIN_TOKEN", "")
    if not token or environ.get("INDIAG_ADMIN_ID"):
        sys.exit("set INDIAG_ADMIN_TOKEN to the root secret (and leave INDIAG_ADMIN_ID unset)")
    root = {"Authorization": f"Bearer {token}"}
    client_token = secrets.token_urlsafe(32)
    status = pair.relay_call(args.relay_url, "PUT", f"/v1/admin/clients/{args.client_id}", root,
                             {"token_sha256": hashlib.sha256(client_token.encode()).hexdigest()})
    if status != 200:
        sys.exit(f"the relay refused to register the client ({status}); is INDIAG_ADMIN_TOKEN the root secret?")

    result = send(args.serial, "CONFIG", url=args.device_url or args.relay_url, id=args.client_id,
                  token=client_token)
    if result != "configured":
        pair.relay_call(args.relay_url, "DELETE", f"/v1/admin/clients/{args.client_id}", root)
        sys.exit(f"the admin app rejected the settings ({result}); the client was removed again")

    key = send(args.serial, "KEY")
    base64.b64decode(key, validate=True)  # refuses an error message posing as a key
    args.out.write_text(pem(key), encoding="ascii")
    if args.cylinders or args.idle_rpm:
        send(args.serial, "PROFILE", cylinders=str(args.cylinders or 0), idle_rpm=str(args.idle_rpm or 0))
    print(f"configured: client {args.client_id}; public key written to {args.out}")
    print("pair sensor phones with: python tools/pair.py --account NAME --relay-url ... "
          f"--recipient-key {args.out}")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--relay-url", required=True, help="how this laptop reaches the relay")
    parser.add_argument("--device-url", help="how the phone reaches it, if different (testing only)")
    parser.add_argument("--client-id", required=True)
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("admin.pub"))
    parser.add_argument("--cylinders", type=int)
    parser.add_argument("--idle-rpm", type=float)
    parser.add_argument("-s", "--serial")
    args = parser.parse_args()
    if not ADDRESS.fullmatch(args.relay_url):
        sys.exit("--relay-url must look like https://relay.example.com")
    if not CLIENT_ID.fullmatch(args.client_id):
        sys.exit("--client-id may use letters, digits, '-' and '_' only")
    return setup(args)


if __name__ == "__main__":
    sys.exit(main())
