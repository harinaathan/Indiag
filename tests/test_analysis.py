import pathlib
import sys
import tempfile
import unittest
import wave

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "analysis"))
import analyse as an  # noqa: E402

RATE = 500
SECONDS = 40


def write_session(folder, jolt_at=None, gap=False):
    """A known shake (20 Hz), a known tone (440 Hz) and optionally one jolt."""
    chunk = pathlib.Path(folder) / "000000"
    chunk.mkdir()
    random = np.random.default_rng(1)
    t = np.arange(SECONDS * RATE) / RATE
    z = 9.8 + 0.3 * np.sin(2 * np.pi * 20 * t) + random.normal(0, 0.02, len(t))
    x = random.normal(0, 0.02, len(t))
    if jolt_at:
        start = int(jolt_at * RATE)
        x[start:start + 25] += 4 * np.hanning(25)
    if gap:
        t = np.where(t > 30, t + 5, t)
    rows = "".join(f"{int((100 + a) * 1e9)},{b:.5f},0.0,{c:.5f}\n" for a, b, c in zip(t, x, z))
    (chunk / "accel.csv").write_text("elapsed_ns,x,y,z\n" + rows + "12345,0.1", encoding="utf-8")
    tone = 0.2 * np.sin(2 * np.pi * 440 * np.arange(10 * 8000) / 8000)
    with wave.open(str(chunk / "audio.wav"), "wb") as stream:
        stream.setnchannels(1)
        stream.setsampwidth(2)
        stream.setframerate(8000)
        stream.writeframes((tone * 32767).astype("<i2").tobytes())


class AnalysisTest(unittest.TestCase):
    def run_session(self, **kwargs):
        with tempfile.TemporaryDirectory() as folder:
            write_session(folder, **{k: v for k, v in kwargs.items() if k in ("jolt_at", "gap")})
            return an.analyse(folder, cylinders=3, rpm=kwargs.get("rpm"))

    def test_known_shake_and_tone_are_recovered_within_one_bin(self):
        result = self.run_session()
        freq, amplitude, _ = result["vibration"]["z"][0]
        self.assertAlmostEqual(freq, 20, delta=result["resolution"])
        self.assertAlmostEqual(amplitude, 0.3 / np.sqrt(2), delta=0.02)
        self.assertAlmostEqual(result["audio"][0][0], 440, delta=0.25)

    def test_idle_speed_of_a_three_cylinder_engine_is_estimated_and_labelled(self):
        result = self.run_session()
        self.assertAlmostEqual(result["rpm"], 800, delta=10)
        self.assertIn("assumed, not confirmed", an.report(result))

    def test_one_jolt_is_found_and_none_invented(self):
        self.assertEqual(self.run_session()["jolts"], [])
        events = self.run_session(jolt_at=12.0)["jolts"]
        self.assertEqual(len(events), 1)
        self.assertAlmostEqual(events[0][0] - 100, 12.0, delta=0.1)
        self.assertEqual(events[0][2], "x")

    def test_gaps_are_reported(self):
        self.assertEqual(len(self.run_session(gap=True)["gaps"]), 1)

    def test_orders_are_matched_and_others_left_unmatched(self):
        self.assertEqual([o for o, _ in an.candidates(20.0, 800, 3, 0.125)], [1.5])
        self.assertEqual(an.candidates(31.0, 800, 3, 0.125), [])


if __name__ == "__main__":
    unittest.main()
