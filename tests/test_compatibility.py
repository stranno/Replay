import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
PHONE = ROOT / "app/src/main/java/replay/app"


class CompatibilityTests(unittest.TestCase):
    def test_api_26_executor(self):
        for source in PHONE.rglob("*.kt"):
            with self.subTest(source=source):
                self.assertNotRegex(source.read_text(), r"\b(mainExecutor|getMainExecutor)\b" if source.name != "MainExecutor.kt" else r"\bmainExecutor\b")
        self.assertIn("ContextCompat.getMainExecutor(this)", (PHONE / "MainExecutor.kt").read_text())

    def test_watch_async_boundaries(self):
        phone = (PHONE / "WatchPhone.kt").read_text()
        self.assertEqual(phone.count("lease.order.current(id)"), 2)
        self.assertIn("previous.token==token", phone)
