import pathlib
import subprocess
import sys
import tempfile
import unittest
import wave

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "voice"))
import stage1_detect as s1  # noqa: E402
import stage2_suppress as s2  # noqa: E402

RATE = 16000
ENGINE_HZ = 28.3


def engine(seconds, random):
    t = np.arange(int(seconds * RATE)) / RATE
    x = sum(0.05 / k * np.sin(2 * np.pi * ENGINE_HZ * k * t) for k in range(1, 12))
    return x + random.normal(0, 0.003, len(t))


def voice(f0, seconds, glide=0.03):
    """Harmonics of a gliding pitch under a vowel-like envelope."""
    t = np.arange(int(seconds * RATE)) / RATE
    pitch = f0 * (1 + glide * np.sin(2 * np.pi * 1.5 * t))
    phase = 2 * np.pi * np.cumsum(pitch) / RATE
    x = sum(np.sin(k * phase) / k * np.exp(-0.5 * ((k * f0 - 700) / 500) ** 2) for k in range(1, 30)
            if k * f0 < 4000)
    return 0.1 * x * np.hanning(len(t)) ** 0.3


def scene(seed=1):
    random = np.random.default_rng(seed)
    audio = engine(12, random)
    audio[int(1.0 * RATE):int(3.0 * RATE)] += voice(110, 2.0)    # man
    audio[int(5.0 * RATE):int(7.0 * RATE)] += voice(210, 2.0)    # woman
    return audio


def band_level(x, lo, hi):
    spec = np.abs(np.fft.rfft(x * np.hanning(len(x)))) ** 2
    f = np.fft.rfftfreq(len(x), 1 / RATE)
    return 10 * np.log10(spec[(f >= lo) & (f <= hi)].sum() + 1e-18)


class VoiceTest(unittest.TestCase):
    def test_detects_both_classes_and_not_the_engine(self):
        found = s1.detect(scene(), RATE, protect_hz=[ENGINE_HZ]).segments
        self.assertEqual([s.label for s in found], ["male", "female"])
        self.assertAlmostEqual(found[0].start, 1.0, delta=0.3)
        self.assertAlmostEqual(found[1].end, 7.0, delta=0.3)

    def test_engine_alone_is_not_speech(self):
        quiet = engine(8, np.random.default_rng(2))
        self.assertEqual(s1.detect(quiet, RATE, protect_hz=[ENGINE_HZ]).segments, [])

    def test_suppression_reduces_voice_and_keeps_engine(self):
        audio = scene()
        found = s1.detect(audio, RATE, protect_hz=[ENGINE_HZ])
        params = s2.Params(protect_hz=(ENGINE_HZ,))
        out, rows = s2.suppress(audio, RATE, found, params)
        self.assertEqual(len(out), len(audio))
        self.assertTrue(all(r["change_db"] < -10 for r in rows), rows)
        # Voice band inside the man's words falls; the engine lines in the same span do not.
        a, b = int(1.5 * RATE), int(2.5 * RATE)
        self.assertLess(band_level(out[a:b], 400, 2000), band_level(audio[a:b], 400, 2000) - 10)
        self.assertAlmostEqual(band_level(out[a:b], 20, 60), band_level(audio[a:b], 20, 60), delta=1.0)
        # Far from any segment the signal is unchanged.
        quiet = slice(int(9 * RATE), int(11 * RATE))
        np.testing.assert_allclose(out[quiet], audio[quiet], atol=1e-6)

    def test_controls_are_adjustable_per_class(self):
        audio = scene()
        found = s1.detect(audio, RATE, protect_hz=[ENGINE_HZ])
        half = s2.suppress(audio, RATE, found, s2.Params(strength={"male": 0.5, "female": 0.0}))[1]
        full = s2.suppress(audio, RATE, found, s2.Params(strength={"male": 1.0, "female": 0.0}))[1]
        self.assertGreater(half[0]["change_db"], full[0]["change_db"])
        self.assertAlmostEqual(full[1]["change_db"], 0.0, delta=0.1)   # women left alone
        none = s2.suppress(audio, RATE, found, s2.Params(strength={"male": 0.0, "female": 0.0}))[0]
        np.testing.assert_allclose(none, audio, atol=1e-9)


class ListenTest(unittest.TestCase):
    def test_exports_audio_and_sped_up_vibration(self):
        sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
        import test_analysis as ta
        with tempfile.TemporaryDirectory() as tmp:
            ta.write_session(tmp)
            out = pathlib.Path(tmp) / "out"
            tool = pathlib.Path(__file__).resolve().parents[1] / "tools" / "listen.py"
            subprocess.run([sys.executable, str(tool), tmp, str(out), "--speed", "8"], check=True,
                           capture_output=True)
            with wave.open(str(out / "vibration-z.wav")) as w:
                self.assertAlmostEqual(w.getframerate(), 4000, delta=40)   # ~500 Hz x 8
                self.assertGreater(w.getnframes() / w.getframerate(), 4)
            self.assertTrue((out / "audio.wav").exists())


if __name__ == "__main__":
    unittest.main()
