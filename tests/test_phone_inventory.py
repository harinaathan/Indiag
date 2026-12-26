import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "tools"))
import phone_inventory as inv  # noqa: E402

FAKE = {
    ("pm", "list", "users"): "Users:\n\tUserInfo{0:Owner:4c13} running\n",
    ("pm", "list", "packages", "-3"): "package:org.example.b\npackage:org.example.a\n",
    ("pm", "list", "packages", "-d"): "",
    ("dumpsys", "account"): (
        "  Account {name=someone@example.com, type=com.example}\n"
        "  history: Account {name=someone@example.com, type=com.example}\n"),
}


def fake_run(*args):
    return FAKE.get(args, "null\n")


class InventoryTest(unittest.TestCase):
    def test_snapshot_sorts_and_removes_duplicates(self):
        data = inv.snapshot(fake_run)
        self.assertEqual(data["user_apps"], ["org.example.a", "org.example.b"])
        self.assertEqual(data["accounts"], ["com.example: someone@example.com"])
        self.assertEqual(len(data["users"]), 1)

    def test_identical_snapshots_have_no_differences(self):
        self.assertEqual(inv.compare(inv.snapshot(fake_run), inv.snapshot(fake_run)), [])

    def test_missing_account_and_changed_setting_are_reported(self):
        before, after = inv.snapshot(fake_run), inv.snapshot(fake_run)
        after["accounts"] = []
        after["settings"]["assistant"] = "other"
        self.assertEqual(inv.compare(before, after), [
            "accounts: missing com.example: someone@example.com",
            "settings: assistant changed",
        ])


if __name__ == "__main__":
    unittest.main()
