import hashlib
import http.client
import json
import pathlib
import sys
import tempfile
import threading
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "server"))
import indiag_server as srv  # noqa: E402


class ServerTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.data = pathlib.Path(folder.name)
        self.token = srv.register(self.data, "alice", "dev1")
        self.server = srv.make_server(self.data, "127.0.0.1", 0)
        self.server.RequestHandlerClass.log_message = lambda *a: None
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.stored = self.data / "accounts/alice/recordings/dev1/100/000000"

    def request(self, method, path, body=b"", token=None, sha=None, device="dev1"):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=10)
        self.addCleanup(connection.close)
        connection.request(method, path, body, {
            "X-Device-Id": device, "Authorization": f"Bearer {token or self.token}",
            "X-SHA256": sha or hashlib.sha256(body).hexdigest()})
        response = connection.getresponse()
        return response.status, json.loads(response.read())

    def test_chunk_is_filed_under_the_account_and_acknowledged(self):
        self.assertEqual(self.request("PUT", "/v1/chunks/100/000000/audio.wav", b"abc")[0], 200)
        status, body = self.request("POST", "/v1/chunks/100/000000/complete",
                                    json.dumps({"files": {"audio.wav": ""}}).encode())
        self.assertEqual(status, 200)
        self.assertEqual(body["files"], {"audio.wav": hashlib.sha256(b"abc").hexdigest()})
        self.assertTrue((self.stored / "manifest.json").exists())

    def test_repeat_is_safe_and_raw_data_is_never_overwritten(self):
        path = "/v1/chunks/100/000000/audio.wav"
        self.assertEqual(self.request("PUT", path, b"abc")[0], 200)
        self.assertEqual(self.request("PUT", path, b"abc")[0], 200)
        self.assertEqual(self.request("PUT", path, b"xyz")[0], 409)
        self.assertEqual((self.stored / "audio.wav").read_bytes(), b"abc")

    def test_wrong_checksum_is_not_stored(self):
        status, _ = self.request("PUT", "/v1/chunks/100/000000/audio.wav", b"abc", sha="0" * 64)
        self.assertEqual(status, 422)
        self.assertFalse(self.stored.exists())

    def test_unknown_device_and_wrong_token_are_refused(self):
        path = "/v1/chunks/100/000000/audio.wav"
        self.assertEqual(self.request("PUT", path, b"a", device="dev2")[0], 401)
        self.assertEqual(self.request("PUT", path, b"a", token="guess")[0], 401)

    def test_paths_outside_the_chunk_are_refused(self):
        for path in ("/v1/chunks/100/000000/../x.wav", "/v1/chunks/../000000/a.wav",
                     "/v1/chunks/100/000000/devices.exe"):
            self.assertEqual(self.request("PUT", path, b"a")[0], 404, path)

    def test_incomplete_chunk_gets_no_manifest(self):
        self.request("PUT", "/v1/chunks/100/000000/audio.wav", b"abc")
        _, body = self.request("POST", "/v1/chunks/100/000000/complete",
                               json.dumps({"files": {"audio.wav": "", "accel.csv": ""}}).encode())
        self.assertNotIn("accel.csv", body["files"])
        self.assertFalse((self.stored / "manifest.json").exists())


if __name__ == "__main__":
    unittest.main()
