"""Make a decrypted session listenable: the cabin audio, and the vibration as sound.

    python tools/listen.py SESSION_FOLDER OUT_FOLDER [--speed 16]

Writes OUT/audio.wav (all chunks in order) and OUT/vibration-x|y|z.wav. Vibration is far below
hearing range, so it is played ``speed`` times faster: a 20 Hz shake at 16x is a 320 Hz tone and
one minute lasts under four seconds. Gaps in the recording become 0.25 s of silence. Amplitude
is normalised per axis, so loudness is not comparable between axes.
"""
import argparse
import pathlib
import sys
import wave

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "analysis"))
import analyse  # noqa: E402


def write(path, samples, rate):
    peak = float(np.max(np.abs(samples))) if len(samples) else 0.0
    scaled = samples / peak * 0.8 if peak > 0 else samples
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(int(rate))
        w.writeframes((scaled * 32767).astype("<i2").tobytes())


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("session")
    p.add_argument("out")
    p.add_argument("--speed", type=float, default=16.0)
    a = p.parse_args()
    out = pathlib.Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    audio, rate, t, xyz, _ = analyse.load_session(a.session)
    if len(audio):
        write(out / "audio.wav", audio, rate)
    vib_rate, pieces, _ = analyse.segments(t, xyz)
    for i, axis in enumerate(analyse.AXES):
        parts = []
        for _, data in pieces:
            column = data[:, i] - data[:, i].mean()
            parts += [column, np.zeros(int(0.25 * vib_rate))]
        if parts:
            write(out / f"vibration-{axis}.wav", np.concatenate(parts), vib_rate * a.speed)
    print(f"audio {len(audio) / rate:.1f} s; vibration {vib_rate:.0f} Hz played {a.speed:g}x -> {out}")


if __name__ == "__main__":
    main()
