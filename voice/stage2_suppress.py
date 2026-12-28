"""Stage 2: reduce the voice components inside the segments stage 1 found.

Not a mute. Inside each segment the signal is transformed with a short-time Fourier transform,
and only the bins that carry the voice are attenuated: the harmonics of the speaker's pitch
(k * f0, up to ``voice_max_hz``) and, optionally, the speech band between them. Everything else,
including engine lines listed in ``protect_hz``, passes unchanged. Segment edges fade in and out.

Every control is a plain number so it can be changed later without retraining anything:
``strength`` per class (0 = untouched, 1 = full ``depth_db``), ``depth_db``, ``width``,
``between`` and ``fade_s``.
"""
from dataclasses import dataclass, field

import numpy as np


@dataclass
class Params:
    strength: dict = field(default_factory=lambda: {"male": 1.0, "female": 1.0, "other": 0.0})
    depth_db: float = 30.0      # attenuation at full strength, on the harmonics
    width: float = 0.12         # harmonic notch half-width as a fraction of f0 (std dev)
    between: float = 0.0        # 0..1: also attenuate the speech band between harmonics
    voice_max_hz: float = 4000.0
    fade_s: float = 0.05
    protect_hz: tuple = ()      # engine lines (Hz) to leave alone
    protect_width_hz: float = 4.0
    protect_max_hz: float = 400.0   # engine orders above this overlap speech too much to keep


def _stft_size(rate):
    n = 1
    while n < rate * 0.085:
        n *= 2
    return n


def _pitch_in(seg, track_t, track_f):
    """The speaker's pitch over time inside one segment, from stage 1's frame track."""
    inside = (track_t >= seg.start) & (track_t <= seg.end) & (track_f > 0)
    if inside.sum() < 3:
        return lambda t: np.full(np.shape(t), seg.f0)
    t, f = track_t[inside], track_f[inside]
    k = 7
    padded = np.pad(f, k // 2, mode="edge")
    f = np.median(np.lib.stride_tricks.sliding_window_view(padded, k), axis=1)
    return lambda x: np.interp(x, t, f)


def _weights(times, segments, params, track):
    """Per-frame (weight 0..1, f0 Hz, strength) from segment margins, faded at the edges."""
    w = np.zeros(len(times))
    f = np.zeros(len(times))
    s = np.zeros(len(times))
    for seg in segments:
        strength = params.strength.get(seg.label, 0.0)
        if strength <= 0:
            continue
        fade = max(params.fade_s, 1e-3)
        ramp = np.clip(np.minimum(times - seg.start, seg.end - times) / fade, 0, 1)
        take = ramp > w
        w = np.where(take, ramp, w)
        f = np.where(take, _pitch_in(seg, *track)(times), f)
        s = np.where(take, strength, s)
    return w, f, s


def suppress(audio, rate, detection, params=None):
    """Return (processed audio, per-segment report). ``detection`` is stage 1's output."""
    segments = detection.segments
    params = params or Params()
    audio = np.asarray(audio, dtype=float)
    n = _stft_size(rate)
    hop = n // 4
    window = np.sqrt(np.hanning(n + 1)[:-1])
    pad = np.concatenate([np.zeros(n), audio, np.zeros(n + hop)])
    frames = 1 + (len(pad) - n) // hop
    times = (np.arange(frames) * hop + n / 2 - n) / rate
    weight, f0s, strengths = _weights(times, segments, params, (detection.times, detection.f0))
    freqs = np.fft.rfftfreq(n, 1 / rate)
    bin_hz = rate / n
    out = np.zeros(len(pad))
    norm = np.zeros(len(pad))
    protect = np.zeros(len(freqs), dtype=bool)
    for line in params.protect_hz:
        for m in range(1, int(params.protect_max_hz / max(line, 1)) + 1):
            protect |= np.abs(freqs - m * line) <= max(params.protect_width_hz, bin_hz)
    for m in range(frames):
        a = m * hop
        block = pad[a:a + n] * window
        if weight[m] > 0 and f0s[m] > 0:
            spec = np.fft.rfft(block)
            depth = params.depth_db * strengths[m] * weight[m]
            gain_db = np.zeros(len(freqs))
            speech = (freqs >= 100) & (freqs <= params.voice_max_hz)
            gain_db[speech] = params.between * depth * 0.5
            for k in range(1, int(params.voice_max_hz / f0s[m]) + 1):
                # Pitch error and glide grow with harmonic number, so the notch widens with it.
                sigma = max(min(f0s[m] * (params.width + 0.01 * k), 0.25 * f0s[m]), 1.5 * bin_hz)
                notch = np.exp(-0.5 * ((freqs - k * f0s[m]) / sigma) ** 2)
                gain_db = np.maximum(gain_db, depth * notch * (freqs <= params.voice_max_hz))
            gain_db[protect] = 0.0
            block = np.fft.irfft(spec * 10 ** (-gain_db / 20), n)
        out[a:a + n] += block * window
        norm[a:a + n] += window ** 2
    out = out / np.maximum(norm, 1e-9)
    out = out[n:n + len(audio)]
    return out, report(audio, out, rate, segments)


def _speech_band(x, rate):
    spec = np.fft.rfft(x * np.hanning(len(x)))
    f = np.fft.rfftfreq(len(x), 1 / rate)
    return float(np.sum(np.abs(spec[(f >= 400) & (f <= 4000)]) ** 2))


def report(before, after, rate, segments):
    """Speech-band (400-4000 Hz, above most engine lines) level change inside each segment, dB (negative = quieter)."""
    rows = []
    for seg in segments:
        a, b = int(seg.start * rate), int(seg.end * rate)
        x, y = before[a:b], after[a:b]
        if len(x) == 0:
            continue
        change = 10 * np.log10((_speech_band(y, rate) + 1e-18) / (_speech_band(x, rate) + 1e-18))
        rows.append({"start": round(seg.start, 3), "end": round(seg.end, 3), "label": seg.label,
                     "f0": round(seg.f0, 1), "change_db": round(float(change), 1)})
    return rows
