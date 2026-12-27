"""Write a synthetic recorded session and what analysis/analyse.py makes of it.

    python tools/make_analysis_vector.py [--out android/admin/src/test/resources/analysis]

The admin app's analysis is a port of analysis/analyse.py. Its tests read the session written here and
must reproduce the numbers in expected.json, so the two implementations cannot drift apart unnoticed.
The signals are made up (an engine at 750 rpm, a few jolts, one short drive) and hold no real data.
The audio is stored as raw samples (audio-<rate>.raw), because .wav files are kept out of the repository
on purpose; the tests rebuild the WAV files.
"""
import argparse
import json
import pathlib
import shutil
import sys
import tempfile
import wave

import numpy as np

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "analysis"))
import analyse  # noqa: E402

ACCEL_RATE = 100
AUDIO_RATE = 4000
CHUNK_SECONDS = 20
GAP_SECONDS = 1.0


def write_chunk(folder, index, start, rng):
    folder.mkdir(parents=True)
    n = CHUNK_SECONDS * ACCEL_RATE
    t = start + np.arange(n) / ACCEL_RATE
    # The sensor's clock is not perfectly even.
    stamp = np.round((t + rng.uniform(-0.0003, 0.0003, n)) * 1e9).astype(np.int64)
    stamp.sort()
    x = 0.05 * np.sin(2 * np.pi * 25 * t) + 0.02 * np.sin(2 * np.pi * 12.5 * t) + rng.normal(0, 0.005, n)
    y = 0.03 * np.sin(2 * np.pi * 25 * t) + rng.normal(0, 0.005, n)
    z = 9.81 + 0.02 * np.sin(2 * np.pi * 12.5 * t) + rng.normal(0, 0.005, n)
    for at in (300 + 700 * index, 1100 + 100 * index):
        x[at] += 1.4
        z[at + 1] -= 0.9
    rows = ["elapsed_ns,x,y,z"] + [f"{s},{a:.6f},{b:.6f},{c:.6f}" for s, a, b, c in zip(stamp, x, y, z)]
    (folder / "accel.csv").write_text("\n".join(rows) + "\n")

    seconds = np.arange(CHUNK_SECONDS)
    speed = np.where((start + seconds >= 30) & (start + seconds < 36), 6.0, 0.0)
    where = ["elapsed_ns,utc_ms,lat,lon,speed_mps,bearing_deg,accuracy_m"] + [
        f"{int((start + s) * 1e9)},{1_700_000_000_000 + int((start + s) * 1000)},12.9,77.6,{v:.2f},90.0,5.0"
        for s, v in zip(seconds, speed)]
    # A killed app can leave a half-written last row; the analysis must ignore it.
    (folder / "location.csv").write_text("\n".join(where) + "\n123456")

    at = start + np.arange(5 * AUDIO_RATE) / AUDIO_RATE
    sound = 0.2 * np.sin(2 * np.pi * 100 * at) + 0.1 * np.sin(2 * np.pi * 200 * at) + rng.normal(0, 0.02, len(at))
    pcm = np.round(np.clip(sound, -1, 1) * 32767).astype("<i2")
    (folder / f"audio-{AUDIO_RATE}.raw").write_bytes(pcm.tobytes())
    with wave.open(str(folder / "audio.wav"), "wb") as stream:
        stream.setnchannels(1)
        stream.setsampwidth(2)
        stream.setframerate(AUDIO_RATE)
        stream.writeframes(pcm.tobytes())


def jsonable(result):
    return json.loads(json.dumps(result, default=lambda o: None if o is None else float(o)))


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("android/admin/src/test/resources/analysis"))
    args = parser.parse_args()
    rng = np.random.default_rng(20261227)
    session = args.out / "session"
    if session.exists():
        sys.exit(f"{session} exists; delete it first")
    work = pathlib.Path(tempfile.mkdtemp()) / "session"
    write_chunk(work / "000001", 0, 0.0, rng)
    write_chunk(work / "000002", 1, CHUNK_SECONDS + GAP_SECONDS, rng)
    shutil.copytree(work, session, ignore=shutil.ignore_patterns("*.wav"))

    expected = {
        "estimated": jsonable(analyse.analyse(work, cylinders=4)),
        "given": jsonable(analyse.analyse(work, cylinders=4, rpm=750.0)),
        "candidates": [
            {"freq": f, "rpm": r, "cylinders": c, "resolution": res,
             "found": [[o, d] for o, d in analyse.candidates(f, r, c, res)]}
            for c in (2, 3, 4, 6) for r, f in ((750.0, 12.5), (750.0, 25.0), (750.0, 6.25), (900.0, 30.0), (900.0, 60.0))
            for res in (0.125,)],
    }
    (args.out / "expected.json").write_text(json.dumps(expected, indent=1) + "\n")
    shutil.rmtree(work.parent)
    print(f"wrote {session} and expected.json")
    print("idle rpm estimated:", expected["estimated"]["rpm"], "jolts:", len(expected["given"]["jolts"]),
          "gaps:", expected["given"]["gaps"])


if __name__ == "__main__":
    main()
