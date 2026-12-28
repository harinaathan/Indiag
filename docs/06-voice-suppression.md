# Voice suppression

Requirement FR-41: remove voices from processed data; raw data stays intact. Adult male and
adult female first.

## Two stages

1. **Detect** (`voice/stage1_detect.py`): where is speech, and which adult class. Output is a
   list of segments (start, end, label, median pitch, confidence) plus a frame pitch track.
2. **Suppress** (`voice/stage2_suppress.py`): inside those segments only, attenuate the bins
   that carry the voice (harmonics of the speaker's pitch, optionally the speech band between
   them). Nothing outside a segment changes. Engine lines given as `protect_hz` are never
   touched.

The stages meet at one data structure (`Detection`), so either can be replaced alone.

Adjustable later, as plain numbers: strength per class (0 to 1), depth in dB, notch width,
`between` (speech band between harmonics), fade length, protected engine lines.

```
python voice/run.py in.wav out.wav --male 1 --female 0.5 --depth 30 --protect-hz 28.3
```

## Why not just a trained model for everything

The point of this recording is the engine. Engine orders sit at 25-400 Hz, the same place as
voice fundamentals (male about 85-180 Hz, female about 165-255 Hz). Any suppressor has to know
which lines are the engine. So stage 2 is parametric and takes the engine lines from the
analysis (`--rpm`, cylinders) instead of learning them. A voice harmonic that lands exactly on a
protected engine line is left in: engine evidence wins over privacy there.

## Status

Prototype on synthetic scenes only (tests/test_voice.py): a gliding harmonic voice over engine
harmonics is detected and labelled, the speech band falls by more than 10 dB, engine lines move
by less than 1 dB, and audio outside segments is unchanged.

**Not shown yet** (needs real recordings, none exist): real speech is not a clean harmonic
series (whisper, consonants, creaky voice are not detected); pitch alone cannot separate two
men or overlapping talkers, and sex is only a pitch guess; road and wind noise are not
modelled; there is no listening test.

## Next steps

1. Record a calibration set from the owner alone (consent is theirs, FR/Q32): speech at idle,
   at speed, windows up and down, plus the same drive without speech.
2. Replace the baseline of stage 1 with a trained VAD plus a small adult male/female
   classifier (ONNX; `onnxruntime` is available on the laptop). Keep the baseline as a
   fallback and as the test oracle.
3. Add unvoiced speech handling to stage 2 (spectral subtraction against a noise floor).
4. Port to the admin phone, as the analysis was, once the parameters settle on the laptop
   (the open decision from [the relay notes](05-relay-protocol.md)).

## Listening to a session

Chunks are encrypted until the admin phone opens them, so listening needs a decrypted session
folder. `python tools/listen.py SESSION OUT` writes `audio.wav` and `vibration-x|y|z.wav`;
vibration is played 16 times faster so a 20 Hz shake is audible.
