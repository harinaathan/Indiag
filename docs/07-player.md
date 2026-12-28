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
- **Vehicle motion and mounting.** The phone's mounting is found from the recording, not assumed
  (`core/Orientation.kt`). *Up* is the gravity direction measured most often over the whole session
  (the mode of a histogram of directions, using only moments when the reading is about 1 g), so the
  usual resting orientation is the flat normal. *Forward* is the horizontal direction in which the
  phone is pushed when the GPS speed rises and pulled back when it falls (needs at least 15 clear
  accelerations); without that it is a guess from how the phone is held (flat: top edge ahead;
  upright: the back faces ahead), and a guessed forward can swap roll and pitch. Every acceleration
  and the gyroscope are then rotated into the car's forward / right / up. Roll is positive right
  side down, pitch nose up, yaw rate right turn. The result is cached per session
  (`orientation.json`) and made again when the session gains chunks; the first play of a long
  session waits for it. A phone moved to a new mount mid-session would be averaged wrongly; sessions
  are separate runs of the sensor app, so a new mount normally means a new session.
- **Limits.** Steady cornering and braking tilt the measured gravity too, so they read as lean:
  this is a body-lean display, not a calibrated attitude. Bumps are the accelerometer minus its own
  one-second average, in the car's axes. The car bobs a few centimetres on bumps (a visual cue, not
  measured travel) and the wheels turn with the GPS speed.

Tested: timeline order and grouping, the frequency shift (amplitude and every frequency), finding the
flat orientation among leaning and speeding-up data, finding forward from GPS, lean in the car's axes
for an off-level mount, and heading wrap-around, in unit tests; the screen was run on the emulator with synthetic
chunks (play, skip across a chunk, change sound mode and speed, real tiles loaded). Not yet: sound heard on a real
phone, a real drive, an hour of chunks (the list loads every chunk's length up front).
