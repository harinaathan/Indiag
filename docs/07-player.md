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
  (`core/Orientation.kt`), over a **rolling minute**: every 5 s a reference is made from the 60 s
  centred on that moment, and the references are interpolated between. *Up* is the gravity direction
  measured most often in the window (the mode of a histogram of directions, using only moments when
  the reading is about 1 g), so the usual resting orientation is the flat normal. A phone that is taken
  off its mount or knocked disturbs the reference for about a minute, and the readout says
  "phone orientation unsettled" while fewer than half of the steady readings agree. *Forward* is
  the horizontal direction in which the phone is pushed when the GPS speed rises and pulled back when
  it falls (needs 8 clear accelerations in the window); a minute without them keeps the last good
  forward, turned to the new up; with none yet it is a guess from how the phone is held (flat: top
  edge ahead; upright: the back faces ahead), and a guessed forward can swap roll and pitch. Every
  acceleration and the gyroscope are rotated into the car's forward / right / up. Roll is positive
  right side down, pitch nose up, yaw rate right turn. A chunk's references are made from it and
  the chunks either side (the window reaches 30 s into each), so playing starts at once.
  The window length and the 50 % limit are guesses to tune on real drives; a window centred on a
  moment looks 30 s ahead as well as behind, which a live display could not.
- **Limits.** Steady cornering and braking tilt the measured gravity too, so they read as lean:
  this is a body-lean display, not a calibrated attitude. Bumps are the accelerometer minus its own
  one-second average, in the car's axes. The car bobs a few centimetres on bumps (a visual cue, not
  measured travel) and the wheels turn with the GPS speed.

Tested: timeline order and grouping, the frequency shift (amplitude and every frequency), finding the
flat orientation among leaning and speeding-up data, finding forward from GPS, lean in the car's axes
for an off-level mount, following a phone moved to a new mount, flagging a phone being handled, and heading wrap-around, in unit tests; the screen was run on the emulator with synthetic
chunks (play, skip across a chunk, change sound mode and speed, real tiles loaded). Not yet: sound heard on a real
phone, a real drive, an hour of chunks (the list loads every chunk's length up front).

## Accounts, sensor phones and cars

Where you choose what to look at:

- **Accounts and cars** (main screen). An account holds any number of sensor phones and any number of
  cars. Sensor phones that have uploaded but are not in an account are listed at the top to be
  assigned (the app only sees device ids; which account a phone was paired to is held by the
  relay, not sent to the admin phone, so you assign it here once, using the names you paired with).
  A phone may have a usual car. Car details are the profile template's fields the analysis uses:
  cylinders, displacement, fuel, turbo, idle speed (A/C off and on), drive, overall gear ratios,
  final drive and tyre size. They are kept in the phone's private storage only, never uploaded.
- **Which car a session uses:** the one chosen for that session (report screen, "Car: ... (change)"),
  else its sensor phone's usual car, else the account's only car. With two cars and no choice the app
  does not guess; it says so and names nothing.
- **Player:** two choosers under the controls, account and sensor phone, filter the list; the last
  choice is remembered.
- **Reports** use the session's car for cylinders and idle speed (the earlier single pair of numbers
  is only a fallback).

## Parts named on the spectrum

On the spectrum overlay, each strong peak is labelled with the likeliest part from the session's car
(`core/Equipment.kt`), written upward from the peak with its frequency:

- Engine orders from an engine speed: idle (and idle with A/C) when stopped; each gear's speed
  when moving, if the profile has gear ratios, final drive and tyre size; otherwise the strongest
  peaks are each tried as the firing frequency and the one that explains most peaks wins.
  Camshaft/valvetrain (0.5x), crank/flywheel/pulleys (1x), combustion pulses (firing frequency, for mounts
  and exhaust), second firing harmonic, accessory drive (2x; the real belt ratio is not in the profile).
- Wheel and driveline from speed and tyre: wheel/tyre (1x), tyre/brake disc/hub bearing (2x), FWD
  driveshaft and CV joints (3x), RWD/AWD propeller shaft and universal joints, differential pinion.
- Fixed bands: engine rocking on its mounts (8-20 Hz), wheel hop (10-16 Hz), body, steering wheel or seat shake
  (18-35 Hz).

These are candidates, not diagnoses: several parts can share a frequency, a match allows 3 % of the
frequency, and without gear ratios the engine speed while driving is itself a guess. Turbocharger
and high-frequency gear-mesh noise are outside what the vibration sensor can see, and tooth counts
and accessory belt ratios are not in the profile yet.


## The screen

The player is the app's only screen. The map fills it. A bar at the top chooses account, sensor phone and car and holds the menu (collect now, accounts and cars, share pairing key, sessions and reports, status). At the bottom, over the map, are one timeline for the whole calendar and clock, and the transport controls. The timeline shows recorded stretches as bars and keeps the line unbroken through gaps. Releasing a scrub jumps to the nearest recorded moment. Zoom cycles All, Day and Hour. Pull the grip up for the playlist, grouped by day and hour, with a flag for each app that was in front; the chips filter by app and mark where it was on the timeline.

## App log and screenshots

The sensor phone writes `apps.csv` (the foreground app, from usage stats, every 2 s), `installed.csv` (package and label) and, if QA is on, `screens.csv` and `screens.bin` (a JPEG every 5 s). The picture-in-picture window shows the last screenshot at or before the playhead, beside the app the log named and the app logged when the shot was taken, so mismatches show.

- Usage access cannot be granted by a device owner. `tools/pair.py` runs `appops set com.indiag.sensor GET_USAGE_STATS allow` after pairing.
- Screenshots exist only in debug builds (an accessibility service, no content access). Enable with `adb shell settings put secure enabled_accessibility_services com.indiag.sensor/.QaService` and `adb shell am broadcast -n com.indiag.sensor/.ControlReceiver -a com.indiag.sensor.APPS --es qa on`.
- Pause rules (`--es pause "pkg1,pkg2"`) zero the audio while a listed app is in front. They are set over adb only; server-side configuration (FR-09) is not built.

## Latency

Chunk close (0-60 s) + upload loop (up to 30 s) + collection (periodic job every 15 min, or Collect now) + load. On the emulator a cold chunk loads in about 1.6 s, mostly the rolling-minute orientation. Timing is logged under the tag `IndiagLatency`; relay-to-store times accumulate in `.latency.csv`.
