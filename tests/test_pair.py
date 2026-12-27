import argparse
import hashlib
import json
import pathlib
import sys
import tempfile
import textwrap
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import pair  # noqa: E402

VECTOR = ROOT / "android/app/src/test/resources/envelope-v1.json"


def pem(body):
    return "-----BEGIN PUBLIC KEY-----\n" + "\n".join(textwrap.wrap(body, 64)) + "\n-----END PUBLIC KEY-----\n"


class FakeRelay(HTTPServer):
    def __init__(self, status=200):
        class Handler(BaseHTTPRequestHandler):
            def handle_any(self):
                length = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(length)) if length else None
                self.server.seen.append((self.command, self.path, dict(self.headers), body))
                self.send_response(self.server.status)
                self.send_header("Content-Length", "2")
                self.end_headers()
                self.wfile.write(b"{}")

            do_PUT = do_DELETE = handle_any
            log_message = lambda *a: None

        super().__init__(("127.0.0.1", 0), Handler)
        self.seen, self.status = [], status
        threading.Thread(target=self.serve_forever, daemon=True).start()

    @property
    def url(self):
        return f"http://127.0.0.1:{self.server_port}"


class PairRelayTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.key = pathlib.Path(folder.name) / "admin.pub"
        self.body = json.loads(VECTOR.read_text())["public_key_x509"]
        self.key.write_text(pem(self.body), encoding="ascii")
        self.relay = FakeRelay()
        self.addCleanup(self.relay.server_close)
        self.addCleanup(self.relay.shutdown)
        self.sent = []

    def phone(self, result="paired"):
        def send(serial, action, **extras):
            self.sent.append((action, extras))
            return "phone-1" if action == "ID" else result
        return send

    def args(self):
        return argparse.Namespace(account="alice", relay_url=self.relay.url,
                                  recipient_key=str(self.key), serial=None)

    def test_registers_only_a_hash_and_gives_the_phone_its_token_and_key(self):
        status = pair.pair_relay(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(0, status)
        method, path, headers, body = self.relay.seen[0]
        self.assertEqual(("PUT", "/v1/admin/devices/phone-1"), (method, path))
        self.assertEqual("Bearer root", headers["Authorization"])
        self.assertNotIn("X-Admin-Id", headers)
        _, extras = self.sent[1]
        self.assertEqual(hashlib.sha256(extras["token"].encode()).hexdigest(), body["token_sha256"])
        self.assertEqual({"account", "token_sha256"}, set(body))
        self.assertEqual(self.body, extras["recipient"])
        self.assertEqual(self.relay.url, extras["url"])
        self.assertNotIn("fingerprint", extras)

    def test_an_administrator_client_identifies_itself(self):
        pair.pair_relay(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "t", "INDIAG_ADMIN_ID": "tablet"})
        self.assertEqual("tablet", self.relay.seen[0][2]["X-Admin-Id"])

    def test_a_refusal_by_the_relay_leaves_the_phone_unpaired(self):
        self.relay.status = 401
        with self.assertRaises(SystemExit):
            pair.pair_relay(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "wrong"})
        self.assertEqual(["ID"], [action for action, _ in self.sent])

    def test_a_phone_that_rejects_the_pairing_is_unregistered_again(self):
        status = pair.pair_relay(self.args(), self.phone("rejected"), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(1, status)
        self.assertEqual(["PUT", "DELETE"], [call[0] for call in self.relay.seen])
        self.assertEqual("/v1/admin/devices/phone-1", self.relay.seen[1][1])

    def test_needs_a_credential_in_the_environment(self):
        with self.assertRaises(SystemExit):
            pair.pair_relay(self.args(), self.phone(), {})
        self.assertEqual([], self.relay.seen)

    def test_reads_only_a_pem_public_key(self):
        self.assertEqual(self.body, pair.public_key(self.key))
        self.key.write_text("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n")
        with self.assertRaises(SystemExit):
            pair.public_key(self.key)
        self.key.write_text("not a key")
        with self.assertRaises(SystemExit):
            pair.public_key(self.key)


if __name__ == "__main__":
    unittest.main()
