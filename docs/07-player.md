# Player on the admin phone

The admin app's "Play recordings" screen plays every collected chunk in time order, grouped by
date and hour, one after another without a gap.

- **Chunk length.** The sensor phone closes a chunk every 60 s (`CHUNK_MS` in `CaptureService`), so
  no chunk is longer than a minute; a chunk is shorter after a restart or an interruption.
- **List.** Day, then hour, then chunks with their start time and length. Tapping a chunk plays from
  it and carries on down the list. The playing chunk is highlighted.
- **Controls.** Previous/next chunk, -30/-10/+10/+30 s (across chunk boundaries), play/pause, stop,
  a position bar, speed 0.5x to 4x (pitch is kept).
- **Sound.** *Audio*, *Audio + vibration* or *Vibration only*. Vibration is shifted up by 250 Hz, not
  sped up: every frequency moves up by the same amount (a 20 Hz shake sounds at 270 Hz), so it stays
  in step with the audio, the map and the clock. It uses the axis that shakes most.
- **Map.** The recorded track on a 50 m grid, north up, with the vehicle at its place and heading.
  There are no map tiles: they would need a network connection and an outside map provider.
- **Vibration spectrum.** 0-250 Hz bars drawn translucently over the map, for the two seconds around
  the playing position, all three axes combined.
- **Vehicle motion.** Roll and pitch are the lean of the gravity direction relative to the chunk's
  own average, so a phone that is not mounted level still reads 0 at rest; steady cornering and
  braking also read as lean. Yaw rate is the gyroscope's rotation about gravity. Heading and position
  come from the location fixes. Bumps are the accelerometer minus its own one-second average, in the
  phone's axes, because the mounting direction in the car is not known. The vehicle symbol's
  outline is the car on the ground and the red body is shifted from it by roll and pitch.

Tested: timeline order and grouping, the frequency shift (amplitude and every frequency), the motion
numbers and heading wrap-around, in unit tests; the screen was run on the emulator with synthetic
chunks (play, skip across a chunk, change sound mode and speed). Not yet: sound heard on a real
phone, a real drive, an hour of chunks (the list loads every chunk's length up front).
