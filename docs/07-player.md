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
- **Scene.** A 3D view in OpenGL ES (no extra libraries): real map tiles on the ground flowing past
  as the car follows the recorded coordinates, the track drawn on them in blue, and the car seen from
  a chase camera 11 m behind, 4 m to the right and 4.5 m above it, looking a little ahead. The car is
  built from boxes and spinning wheels in code, not a modelled asset; a better model can replace it.
  Without a location fix there is no map, only a plain ground.
- **Map tiles.** OpenStreetMap, 5 x 5 tiles around the car, kept on disk (`cacheDir/tiles`) so a route
  already driven shows again offline. The tile server sees which places are viewed (tile numbers
  and the app name), never the recordings. This needs the OpenStreetMap usage policy to be respected:
  light personal use is fine; a different provider can be set in `TileSource`.
- **Vibration spectrum.** 0-250 Hz bars drawn translucently over the scene, for the two seconds around
  the playing position, all three axes combined.
- **Vehicle motion.** Roll and pitch are the lean of the gravity direction relative to the chunk's
  own average, so a phone that is not mounted level still reads 0 at rest; steady cornering and
  braking also read as lean. Yaw rate is the gyroscope's rotation about gravity. Heading and position
  come from the location fixes. Bumps are the accelerometer minus its own one-second average, in the
  phone's axes, because the mounting direction in the car is not known. The car body rolls and pitches by those angles about its ground contact, bumps move it up and down
  a few centimetres (a visual cue, not measured travel), and the wheels turn with the GPS speed.
  Roll and pitch signs depend on the mount: `ROLL_SIGN` and `PITCH_SIGN` in `Scene` flip them.

Tested: timeline order and grouping, the frequency shift (amplitude and every frequency), the motion
numbers and heading wrap-around, in unit tests; the screen was run on the emulator with synthetic
chunks (play, skip across a chunk, change sound mode and speed, real tiles loaded). Not yet: sound heard on a real
phone, a real drive, an hour of chunks (the list loads every chunk's length up front).
