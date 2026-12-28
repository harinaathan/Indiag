"""Run both stages on a WAV file. The input is never modified.

    python voice/run.py in.wav out.wav [--male 1.0] [--female 1.0] [--depth 30] [--between 0]
        [--protect-hz 28.3 ...] [--list-only]
"""
import argparse
import json
import pathlib
import sys
import wave

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import stage1_detect as s1  # noqa: E402
import stage2_suppress as s2  # noqa: E402


def read_wav(path):
    with wave.open(str(path)) as w:
        rate = w.getframerate()
        raw = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2")
    return raw / 32768, rate


def write_wav(path, audio, rate):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes((np.clip(audio, -1, 1) * 32767).astype("<i2").tobytes())


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("input")
    p.add_argument("output")
    p.add_argument("--male", type=float, default=1.0)
    p.add_argument("--female", type=float, default=1.0)
    p.add_argument("--depth", type=float, default=30.0)
    p.add_argument("--between", type=float, default=0.0)
    p.add_argument("--protect-hz", type=float, nargs="*", default=[])
    p.add_argument("--list-only", action="store_true")
    a = p.parse_args()
    if pathlib.Path(a.input).resolve() == pathlib.Path(a.output).resolve():
        sys.exit("refusing to overwrite the input")
    audio, rate = read_wav(a.input)
    found = s1.detect(audio, rate, protect_hz=a.protect_hz)
    if a.list_only:
        print(json.dumps([vars(s) for s in found.segments], indent=1))
        return
    params = s2.Params(strength={"male": a.male, "female": a.female, "other": 0.0},
                       depth_db=a.depth, between=a.between, protect_hz=tuple(a.protect_hz))
    out, rows = s2.suppress(audio, rate, found, params)
    write_wav(a.output, out, rate)
    print(json.dumps(rows, indent=1))


if __name__ == "__main__":
    main()
