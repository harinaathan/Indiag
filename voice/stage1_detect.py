"""Stage 1: find speech and say which adult voice class it is.

Baseline detector, numpy only: a frame is voiced when its autocorrelation has a strong peak in
the pitch range 70-400 Hz and it is clearly louder than the quietest part of the recording.
Voiced runs are joined, padded, and labelled by median pitch. Pitch lines that coincide with
known engine lines (``protect_hz``) are never taken as voice.

This is the replaceable part: a trained detector (VAD plus speaker embeddings) only has to return
the same ``Detection``. Pitch alone cannot tell two men apart or follow overlapping talkers.
"""
from dataclasses import dataclass

import numpy as np

F0_RANGE = (70.0, 400.0)
MALE_MAX_HZ = 165.0      # below: adult male
FEMALE_MAX_HZ = 300.0    # up to here: adult female; higher is left alone (children, noise)


@dataclass
class Segment:
    start: float
    end: float
    label: str           # "male", "female" or "other"
    f0: float            # median pitch, Hz
    confidence: float    # mean periodicity of the voiced frames, 0..1


@dataclass
class Detection:
    segments: list
    times: np.ndarray    # frame centres, seconds
    f0: np.ndarray       # Hz per frame, 0 where not voiced


def pitch_track(audio, rate, frame_s=0.04, hop_s=0.016):
    """Return (times, f0, periodicity, energy) per frame."""
    size, hop = int(rate * frame_s), int(rate * hop_s)
    window = np.hanning(size)
    freqs = np.fft.rfftfreq(2 * size, 1 / rate)
    # Harmonics, not the fundamental: engine lines dominate below ~150 Hz.
    band = (freqs >= 150) & (freqs <= 1500)
    loud_band = (freqs >= 150) & (freqs <= 3500)
    lo, hi = int(rate / F0_RANGE[1]), int(rate / F0_RANGE[0])
    starts = range(0, max(len(audio) - size, 0) + 1, hop)
    times, f0, per, energy = [], [], [], []
    for s in starts:
        block = audio[s:s + size]
        if len(block) < size:
            break
        spec = np.fft.rfft(block * window, 2 * size)
        power = np.where(band, np.abs(spec) ** 2, 0)
        ac = np.fft.irfft(power)[:hi + 1]
        total = ac[0] + 1e-18
        lag = lo + int(np.argmax(ac[lo:hi + 1]))
        times.append((s + size / 2) / rate)
        shift = 0.0
        if lo < lag < hi:
            curve = ac[lag - 1] - 2 * ac[lag] + ac[lag + 1]
            shift = 0.5 * (ac[lag - 1] - ac[lag + 1]) / curve if curve else 0.0
        per.append(float(ac[lag] / total))
        f0.append(rate / (lag + shift))
        energy.append(float(np.sum(np.abs(spec[loud_band[:len(spec)]]) ** 2)))
    return np.array(times), np.array(f0), np.array(per), np.array(energy)


def _near_line(f0, lines, tolerance=0.03):
    for line in lines:
        for m in range(1, 17):
            if abs(f0 - m * line) < tolerance * f0:
                return True
    return False


def _runs(flags, max_gap, min_len):
    """Index ranges of True runs, bridging gaps up to ``max_gap`` frames, dropping short ones."""
    idx = np.flatnonzero(flags)
    runs = []
    for i in idx:
        if runs and i - runs[-1][1] <= max_gap + 1:
            runs[-1][1] = i
        else:
            runs.append([i, i])
    return [(a, b) for a, b in runs if b - a + 1 >= min_len]


def detect(audio, rate, protect_hz=(), threshold=0.4, pad_s=0.05, hop_s=0.016,
           bridge_s=0.4, min_s=0.15):
    audio = np.asarray(audio, dtype=float)
    times, f0, per, energy = pitch_track(audio, rate, hop_s=hop_s)
    if len(times) == 0:
        return Detection([], times, f0)
    loud = energy > 4 * (np.percentile(energy, 20) + 1e-12)
    in_range = (f0 > F0_RANGE[0] * 1.02) & (f0 < F0_RANGE[1] * 0.98)
    voiced = (per > threshold) & loud & in_range
    if protect_hz:
        voiced &= ~np.array([_near_line(v, protect_hz) for v in f0])
    segments = []
    for a, b in _runs(voiced, int(bridge_s / hop_s), int(min_s / hop_s)):
        track = f0[a:b + 1][voiced[a:b + 1]]
        median = float(np.median(track))
        label = "male" if median < MALE_MAX_HZ else "female" if median < FEMALE_MAX_HZ else "other"
        segments.append(Segment(max(times[a] - pad_s, 0.0), times[b] + pad_s, label, median,
                                float(per[a:b + 1][voiced[a:b + 1]].mean())))
    return Detection(segments, times, np.where(voiced, f0, 0.0))
