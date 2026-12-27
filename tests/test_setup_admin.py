import argparse
import base64
import hashlib
import pathlib
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
sys.path.insert(0, str(ROOT / "tests"))
import setup_admin  # noqa: E402
from test_pair import FakeRelay  # noqa: E402

KEY = base64.b64encode(bytes(range(200))).decode()


class SetupAdminTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = pathlib.Path(folder.name) / "admin.pub"
        self.relay = FakeRelay()
        self.addCleanup(self.relay.server_close)
        self.addCleanup(self.relay.shutdown)
        self.sent = []

    def phone(self, config="configured", key=KEY):
        def send(serial, action, **extras):
            self.sent.append((action, extras))
            return {"CONFIG": config, "KEY": key, "PROFILE": "saved"}[action]
        return send

    def args(self, **more):
        return argparse.Namespace(relay_url=self.relay.url, device_url=None, client_id="tablet",
                                  out=self.out, cylinders=None, idle_rpm=None, serial=None, **more)

    def test_gives_the_phone_its_own_credential_and_saves_its_key(self):
        status = setup_admin.setup(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(0, status)
        method, path, headers, body = self.relay.seen[0]
        self.assertEqual(("PUT", "/v1/admin/clients/tablet"), (method, path))
        self.assertEqual("Bearer root", headers["Authorization"])
        _, extras = self.sent[0]
        self.assertEqual(hashlib.sha256(extras["token"].encode()).hexdigest(), body["token_sha256"])
        self.assertNotEqual("root", extras["token"])
        self.assertEqual("tablet", extras["id"])
        text = self.out.read_text()
        self.assertTrue(text.startswith("-----BEGIN PUBLIC KEY-----\n"))
        self.assertEqual(KEY, "".join(text.splitlines()[1:-1]))

    def test_a_different_address_can_be_given_to_the_phone(self):
        args = self.args()
        args.device_url = "https://relay.example.com"
        setup_admin.setup(args, self.phone(), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual("https://relay.example.com", self.sent[0][1]["url"])

    def test_the_vehicle_is_passed_on_when_given(self):
        args = self.args()
        args.cylinders, args.idle_rpm = 4, 850.0
        setup_admin.setup(args, self.phone(), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(("PROFILE", {"cylinders": "4", "idle_rpm": "850.0"}), self.sent[-1])

    def test_a_client_credential_is_not_accepted_in_place_of_the_root_secret(self):
        with self.assertRaises(SystemExit):
            setup_admin.setup(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "t", "INDIAG_ADMIN_ID": "other"})
        with self.assertRaises(SystemExit):
            setup_admin.setup(self.args(), self.phone(), {})
        self.assertEqual([], self.relay.seen)

    def test_a_relay_refusal_leaves_the_phone_alone(self):
        self.relay.status = 401
        with self.assertRaises(SystemExit):
            setup_admin.setup(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "wrong"})
        self.assertEqual([], self.sent)
        self.assertFalse(self.out.exists())

    def test_a_phone_that_rejects_the_settings_is_unregistered_again(self):
        with self.assertRaises(SystemExit):
            setup_admin.setup(self.args(), self.phone(config="rejected"), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(["PUT", "DELETE"], [call[0] for call in self.relay.seen])
        self.assertFalse(self.out.exists())

    def test_an_error_message_is_not_written_as_a_key(self):
        with self.assertRaises(Exception):
            setup_admin.setup(self.args(), self.phone(key="failed: SecurityException"), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertFalse(self.out.exists())

    def test_the_key_round_trips_into_what_pair_py_reads(self):
        sys.path.insert(0, str(ROOT / "tools"))
        import pair
        setup_admin.setup(self.args(), self.phone(), {"INDIAG_ADMIN_TOKEN": "root"})
        self.assertEqual(KEY, pair.public_key(self.out))


if __name__ == "__main__":
    unittest.main()
