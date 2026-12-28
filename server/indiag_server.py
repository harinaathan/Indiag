"""Indiag receiving server: stores chunks from paired phones under the owner's account.

    python server/indiag_server.py pair --account NAME --device-id ID
    python server/indiag_server.py serve [--host 0.0.0.0] [--port 8443]

Everything lives under --data (default data/server, ignored by Git):
    devices.json                     device ID -> account and token hash
    server.crt, server.key           self-signed certificate, pinned by the phones
    accounts/<account>/recordings/<device>/<session>/<chunk>/
"""
import argparse
import hashlib
import hmac
import json
import os
import pathlib
import re
import secrets
import shutil
import ssl
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_BODY = 64 * 1024 * 1024
MIN_FREE = 1024 * 1024 * 1024
NAME = re.compile(r"[A-Za-z0-9_-]{1,64}")
CHUNK = r"/v1/chunks/(\d{1,20})/(\d{6,10})"
FILE_PATH = re.compile(CHUNK + r"/([a-z_]{1,32}\.(?:wav|csv|json|bin))")
COMPLETE_PATH = re.compile(CHUNK + r"/complete")


def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()


def file_hash(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(64 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def load_devices(data):
    path = data / "devices.json"
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}


def register(data, account, device_id):
    """Map a device to an account and return its new token. Only the hash is kept."""
    if not (NAME.fullmatch(account) and NAME.fullmatch(device_id)):
        raise ValueError("account and device ID may use letters, digits, '-' and '_' only")
    data.mkdir(parents=True, exist_ok=True)
    devices = load_devices(data)
    token = secrets.token_urlsafe(32)
    devices[device_id] = {"account": account, "token_sha256": token_hash(token)}
    write_durably(data / "devices.json", json.dumps(devices, indent=2).encode())
    return token


def certificate(data):
    """Create the server certificate once and return (cert, key, SHA-256 fingerprint)."""
    cert, key = data / "server.crt", data / "server.key"
    if not (cert.exists() and key.exists()):
        data.mkdir(parents=True, exist_ok=True)
        openssl = shutil.which("openssl") or r"C:\Program Files\Git\usr\bin\openssl.exe"
        subprocess.run(
            [openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650",
             "-subj", "/CN=indiag", "-keyout", str(key), "-out", str(cert)],
            check=True, capture_output=True)
    der = ssl.PEM_cert_to_DER_cert(cert.read_text(encoding="ascii"))
    return cert, key, hashlib.sha256(der).hexdigest()


def write_durably(path, content):
    """Replace path so that it holds either the old or the complete new content."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f"{path.name}.{secrets.token_hex(4)}.tmp")
    with open(temporary, "wb") as stream:
        stream.write(content)
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(temporary, path)


class Handler(BaseHTTPRequestHandler):
    timeout = 60

    def reply(self, status, body=None):
        content = json.dumps(body or {}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def device_dir(self):
        """The sending device's folder, or None if it is not registered with this token."""
        device_id = self.headers.get("X-Device-Id", "")
        token = self.headers.get("Authorization", "").removeprefix("Bearer ")
        device = load_devices(self.server.data).get(device_id)
        if not device or not hmac.compare_digest(device["token_sha256"], token_hash(token)):
            return None
        return self.server.data / "accounts" / device["account"] / "recordings" / device_id

    def body(self):
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            return None
        if not 0 <= length <= MAX_BODY:
            return None
        content = self.rfile.read(length)
        return content if len(content) == length else None

    def do_PUT(self):
        root = self.device_dir()
        if root is None:
            return self.reply(401)
        content = self.body()
        if content is None:
            return self.reply(400)
        if shutil.disk_usage(self.server.data).free < MIN_FREE:
            return self.reply(507)
        if self.path == "/v1/events":
            write_durably(root / "events.log", content)
            return self.reply(200)
        match = FILE_PATH.fullmatch(self.path)
        if not match:
            return self.reply(404)
        sha = hashlib.sha256(content).hexdigest()
        if sha != self.headers.get("X-SHA256"):
            return self.reply(422)
        session, chunk, name = match.groups()
        target = root / session / chunk / name
        # Raw data is never modified: a repeat must be identical.
        if target.exists():
            return self.reply(200 if file_hash(target) == sha else 409)
        write_durably(target, content)
        self.reply(200)

    def do_POST(self):
        root = self.device_dir()
        if root is None:
            return self.reply(401)
        match = COMPLETE_PATH.fullmatch(self.path)
        content = self.body()
        if not match or content is None:
            return self.reply(400)
        try:
            names = list(json.loads(content)["files"])
        except (ValueError, KeyError, TypeError):
            return self.reply(400)
        folder = root.joinpath(*match.groups())
        stored = {}
        for name in names:
            if not FILE_PATH.fullmatch(f"/v1/chunks/0/000000/{name}"):
                return self.reply(400)
            if (folder / name).is_file():
                stored[name] = file_hash(folder / name)
        if names and len(stored) == len(names):
            write_durably(folder / "manifest.json", json.dumps(stored).encode())
        self.reply(200, {"files": stored})


def make_server(data, host, port):
    server = ThreadingHTTPServer((host, port), Handler)
    server.data = pathlib.Path(data)
    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--data", type=pathlib.Path, default=pathlib.Path("data/server"))
    sub = parser.add_subparsers(dest="command", required=True)
    pair = sub.add_parser("pair", help="register a device and print its pairing values")
    pair.add_argument("--account", required=True)
    pair.add_argument("--device-id", required=True)
    serve = sub.add_parser("serve")
    serve.add_argument("--host", default="127.0.0.1",
                       help="0.0.0.0 to accept phones on the local network")
    serve.add_argument("--port", type=int, default=8443)
    args = parser.parse_args()

    cert, key, fingerprint = certificate(args.data)
    if args.command == "pair":
        token = register(args.data, args.account, args.device_id)
        print(json.dumps({"token": token, "fingerprint": fingerprint}))
        return
    server = make_server(args.data, args.host, args.port)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    server.socket = context.wrap_socket(server.socket, server_side=True,
                                        do_handshake_on_connect=False)
    print(f"Indiag server on {args.host}:{args.port}, data in {args.data}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    sys.exit(main())
