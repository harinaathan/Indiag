"""First-pass analysis of one recorded session: spectra, idle jolts and candidate sources.

    python analysis/analyse.py data/server/accounts/NAME/recordings/DEVICE/SESSION \\
        [--profile data/accounts/NAME/vehicle-profile.yaml] [--rpm 850] [--out report.md]

It lists candidates, not a diagnosis. Amplitudes are not calibrated: compare only recordings
made with the same phone in the same mount.
"""
import argparse
import csv
import pathlib
import sys
import wave

import numpy as np

STATIONARY_MPS = 0.5
IDLE_RPM_RANGE = (600, 1100)
AXES = "xyz"


def read_csv(path):
    if not path.exists() or path.stat().st_size == 0:
        return []
    with open(path, newline="", encoding="utf-8") as stream:
        rows = list(csv.DictReader(stream))
    # A killed app can leave a half-written last row.
    return [r for r in rows if all(v not in (None, "") for v in r.values())]


def load_session(folder):
    """Return (audio, audio_rate, accel_seconds, accel_xyz, speeds) for all chunks."""
    audio, rate, accel, location = [], 48_000, [], []
    for chunk in sorted(p for p in pathlib.Path(folder).iterdir() if p.is_dir()):
        if (chunk / "audio.wav").exists():
            with wave.open(str(chunk / "audio.wav")) as stream:
                rate = stream.getframerate()
                frames = stream.readframes(stream.getnframes())
            audio.append(np.frombuffer(frames, dtype="<i2") / 32768)
        accel += read_csv(chunk / "accel.csv")
        location += read_csv(chunk / "location.csv")
    t = np.array([int(r["elapsed_ns"]) for r in accel], dtype=np.int64) / 1e9
    xyz = np.array([[float(r[a]) for a in AXES] for r in accel]).reshape(-1, 3)
    speeds = [(int(r["elapsed_ns"]) / 1e9, float(r["speed_mps"])) for r in location]
    return (np.concatenate(audio) if audio else np.zeros(0)), rate, t, xyz, speeds


def segments(t, xyz, max_gap=0.5):
    """Split at gaps and resample each piece to a uniform rate. Returns (rate, pieces, gaps)."""
    if len(t) < 2:
        return 0.0, [], []
    order = np.argsort(t, kind="stable")
    t, xyz = t[order], xyz[order]
    steps = np.diff(t)
    rate = 1 / float(np.median(steps[steps > 0]))
    breaks = np.flatnonzero(steps > max_gap)
    gaps = [(float(t[i]), float(steps[i])) for i in breaks]
    pieces = []
    for first, last in zip([0, *(breaks + 1)], [*(breaks + 1), len(t)]):
        if last - first < 2:
            continue
        grid = np.arange(t[first], t[last - 1], 1 / rate)
        data = np.column_stack([np.interp(grid, t[first:last], xyz[first:last, i]) for i in range(3)])
        pieces.append((grid, data))
    return rate, pieces, gaps


def spectrum(pieces, rate, seconds=8.0):
    """Welch average of Hann windows over 1-D pieces; returns (frequencies, rms amplitude)."""
    longest = max((len(p) for p in pieces), default=0)
    size = min(int(rate * seconds), longest)
    if size < 16:
        return np.zeros(0), np.zeros(0)
    window = np.hanning(size)
    total, count = 0, 0
    for piece in pieces:
        for start in range(0, len(piece) - size + 1, size // 2):
            block = piece[start:start + size]
            total = total + np.abs(np.fft.rfft((block - block.mean()) * window)) ** 2
            count += 1
    # A sine of amplitude A reads as its RMS value, A / sqrt(2).
    amplitude = np.sqrt(total / count) * np.sqrt(2) / window.sum()
    return np.fft.rfftfreq(size, 1 / rate), amplitude


def peaks(freqs, amplitude, count=8, prominence=6.0, lowest=2.0):
    """Strongest local maxima that stand well above the median level."""
    if len(freqs) < 3:
        return []
    floor = float(np.median(amplitude)) + 1e-12
    found = []
    for i in range(1, len(amplitude) - 1):
        left, mid, right = amplitude[i - 1:i + 2]
        if freqs[i] >= lowest and mid > left and mid >= right and mid > prominence * floor:
            curve = left - 2 * mid + right
            shift = 0.5 * (left - right) / curve if curve else 0.0
            found.append((float(freqs[i] + shift * (freqs[1] - freqs[0])), float(mid), float(mid / floor)))
    return sorted(found, key=lambda p: -p[1])[:count]


def jolts(pieces, rate, minimum=0.5, factor=8.0):
    """Short events that stand out from the steady vibration: (time, strength, axis)."""
    events = []
    width = max(int(rate), 3)
    for grid, data in pieces:
        if len(grid) < width * 2:
            continue
        kernel = np.ones(width) / width
        base = np.column_stack([
            np.convolve(np.pad(data[:, i], width // 2, mode="edge"), kernel, "same")[width // 2:][:len(grid)]
            for i in range(3)])
        moving = np.abs(data - base)
        size = moving.max(axis=1)
        median = np.median(size)
        limit = max(minimum, median + factor * np.median(np.abs(size - median)), 2.5 * np.percentile(size, 95))
        for i in np.flatnonzero(size > limit):
            event = (float(grid[i]), float(size[i]), AXES[int(moving[i].argmax())])
            if events and event[0] - events[-1][0] < 0.5:
                if event[1] > events[-1][1]:
                    events[-1] = event
            else:
                events.append(event)
    return events


def estimate_idle_rpm(found, cylinders):
    """RPM whose firing frequency is the strongest peak in the idle range, or None."""
    firing = cylinders / 2
    low, high = (firing * r / 60 for r in IDLE_RPM_RANGE)
    inside = [p for p in found if low <= p[0] <= high]
    return max(inside, key=lambda p: p[1])[0] / firing * 60 if inside else None


def candidates(freq, rpm, cylinders, resolution):
    """Engine orders that explain a frequency, with what shares that order."""
    crank = rpm / 60
    firing = cylinders / 2
    known = {
        0.5: "camshaft speed: uneven combustion between cylinders, injector or valve fault",
        1.0: "crankshaft speed: crank, flywheel, clutch or pulley imbalance",
        firing: "firing frequency: normal combustion; high levels point to mounts or exhaust contact",
        2.0: "twice crankshaft speed: accessory drive or secondary engine forces",
        2 * firing: "second firing harmonic: combustion, mounts or exhaust",
    }
    if cylinders == 3:
        known[1.0] += "; three-cylinder engines also rock at this order by design"
    tolerance = max(resolution, 0.02 * freq)
    return [(order, text) for order, text in sorted(known.items()) if abs(freq - order * crank) <= tolerance]


def moving_mask(times, speeds):
    if not speeds:
        return None
    at, speed = zip(*sorted(speeds))
    return np.interp(times, at, speed) > STATIONARY_MPS


def analyse(folder, cylinders=None, rpm=None):
    audio, audio_rate, t, xyz, speeds = load_session(folder)
    rate, pieces, gaps = segments(t, xyz)
    idle = []
    for grid, data in pieces:
        moving = moving_mask(grid, speeds)
        if moving is None:
            idle.append((grid, data))
            continue
        edges = np.flatnonzero(np.diff(np.r_[True, moving, True].astype(int)))
        idle += [(grid[a:b], data[a:b]) for a, b in zip(edges[::2], edges[1::2]) if b - a > 1]
    vibration, resolution = {}, 0.0
    for i, axis in enumerate(AXES):
        freqs, amplitude = spectrum([data[:, i] for _, data in idle], rate)
        vibration[axis] = peaks(freqs, amplitude)
        if len(freqs) > 1:
            resolution = float(freqs[1])
    estimated = False
    if rpm is None and cylinders:
        rpm = estimate_idle_rpm([p for found in vibration.values() for p in found], cylinders)
        estimated = rpm is not None
    freqs, amplitude = spectrum([audio], audio_rate, seconds=4.0)
    return {
        "accel_rate": rate, "resolution": resolution, "gaps": gaps,
        "idle_seconds": sum(len(g) for g, _ in idle) / rate if rate else 0.0,
        "location_known": bool(speeds), "vibration": vibration,
        "audio": peaks(freqs, amplitude, lowest=15.0), "jolts": jolts(idle, rate) if rate else [],
        "rpm": rpm, "rpm_estimated": estimated, "cylinders": cylinders,
        "start": float(t.min()) if len(t) else 0.0,
    }


def report(result):
    lines = ["# Indiag session report", "",
             "Candidates, not a diagnosis. Amplitudes are uncalibrated.", "",
             f"- Accelerometer rate: {result['accel_rate']:.0f} Hz "
             f"(sees up to {result['accel_rate'] / 2:.0f} Hz)",
             f"- Stationary data: {result['idle_seconds']:.0f} s"
             + ("" if result["location_known"] else " (no location: all data treated as stationary)"),
             f"- Gaps in motion data: {len(result['gaps'])}"]
    if result["rpm"]:
        source = "estimated from the vibration itself" if result["rpm_estimated"] else "given"
        lines.append(f"- Idle speed: {result['rpm']:.0f} rpm ({source})")
    lines += ["", "## Vibration peaks while stationary", "",
              "| Axis | Hz | RMS m/s² | Above floor | Candidates |", "|---|---|---|---|---|"]
    for axis, found in result["vibration"].items():
        for freq, amplitude, ratio in found:
            explained = []
            if result["rpm"] and result["cylinders"]:
                explained = candidates(freq, result["rpm"], result["cylinders"], result["resolution"])
            text = "; ".join(f"order {o:g}, {d}" for o, d in explained) or "unmatched"
            lines.append(f"| {axis} | {freq:.2f} | {amplitude:.3f} | {ratio:.0f}× | {text} |")
    if result["rpm_estimated"]:
        lines += ["", "The idle speed was taken from these peaks, so the firing-frequency match is "
                  "assumed, not confirmed. Give --rpm from the tachometer or OBD-II."]
    lines += ["", "## Sound peaks (whole session)", "", "| Hz | Level | Above floor |", "|---|---|---|"]
    lines += [f"| {f:.1f} | {a:.5f} | {r:.0f}× |" for f, a, r in result["audio"]]
    lines += ["", f"## Jolts while stationary: {len(result['jolts'])}", "",
              "| Seconds into session | m/s² | Strongest axis |", "|---|---|---|"]
    lines += [f"| {t - result['start']:.1f} | {s:.2f} | {a} |" for t, s, a in result["jolts"][:50]]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("session", type=pathlib.Path)
    parser.add_argument("--profile", type=pathlib.Path, help="account vehicle profile (YAML)")
    parser.add_argument("--rpm", type=float, help="measured idle speed")
    parser.add_argument("--out", type=pathlib.Path)
    args = parser.parse_args()
    cylinders, rpm = None, args.rpm
    if args.profile:
        import yaml
        vehicle = (yaml.safe_load(args.profile.read_text(encoding="utf-8")) or {}).get("vehicle") or {}
        cylinders = vehicle.get("cylinders")
        rpm = rpm or vehicle.get("idle_rpm_ac_off")
    text = report(analyse(args.session, cylinders, rpm))
    if args.out:
        args.out.write_text(text, encoding="utf-8")
    else:
        sys.stdout.reconfigure(encoding="utf-8")
        print(text, end="")


if __name__ == "__main__":
    main()
