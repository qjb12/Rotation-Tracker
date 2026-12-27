# Rotation Tracker

An Android app that measures a golf swing with two small motion sensors: one clipped to your belt, one strapped to the club shaft. It records each swing at 1,000 samples a second, then shows how your hips and club moved, separately and against each other.

You can use either sensor alone or both together. You can also explore the app with no hardware: it comes with a **Preview** player holding simulated swings.

## What it measures

**Hips**
- Turn at the top, how far the hips open after it, and peak rotation speed
- Forward bend and hip tilt, measured against gravity
- Backswing time and tempo

**Club**
- Tempo, with backswing and downswing times
- Swing plane going back and coming down
- Shaft position at the top, compared with a target for the club you're using
- Shaft angle at address and backswing length
- Peak shaft speed, for comparing your own swings with the same club

**Both together**
- The order in which hips and club start, peak and reach the top
- Hip turn when the shaft is level, and at impact
- How much the shaft lifts for each degree of hip turn in the backswing

Each swing can be replayed in slow motion with face-on and down-the-line views. Swings are saved per player and per club, with trends, comparisons and a text export.

## Hardware

For each sensor (hip and club):

- Waveshare ESP32-S3-Zero
- Adafruit ISM330DHCX motion sensor, wired over I2C at address `0x6A`: SDA to GPIO 10, SCL to GPIO 11
- A battery, and a belt clip or shaft strap

You also need a phone running Android 10 or later.

## Set up the sensors

The current sketches are `firmware/HipSensor/New_HipSensor.ino` and `firmware/ClubSensor/New_ClubSensor.ino`. The files without `New_` are older versions.

1. Copy `.env.example` to `.env` and fill in your hotspot name and password, plus a password for the sensors' own networks. Git ignores `.env`, so these stay on your computer.
2. [Build the app](#build-the-app) once. This also writes your values to a `secrets.h` file next to each sketch, so the app and the sensors always match.
3. In the Arduino IDE, install ESP32 board support and the **Adafruit ISM330DHCX** library with its dependencies. Then copy each `New_` sketch, along with its `secrets.h`, into its own folder named after the sketch, such as `New_HipSensor/New_HipSensor.ino`. The IDE compiles every `.ino` in a folder together, so the old and new versions can't be built side by side. Keep these copies outside the project folder.
4. Select your ESP32-S3 board and turn on PSRAM under **Tools > PSRAM**. Without it, the sample buffers can leave Wi-Fi short of memory.
5. Upload each sketch to its board. `UNIT_CLUB` is already set to `0` in the hip sketch and `1` in the club sketch.

If you change `.env` later, build and install the app again, then copy the new `secrets.h` files and upload both sketches again.

## Build the app

Open the project in Android Studio, let Gradle sync, and run the `app` configuration on your phone.

Or from a terminal (on macOS or Linux, use `./gradlew`):

```
gradlew.bat assembleDebug
gradlew.bat testDebugUnitTest
```

The first command builds `app/build/outputs/apk/debug/app-debug.apk`. The second runs the unit tests, which need neither a phone nor sensors.

The app builds without a `.env` file, and the Preview player works, but it can't connect to sensors. Your `.env` values are built into the APK, so don't share an APK you've built with real passwords.

## Record a swing

1. **Turn on your phone's hotspot**, on the 2.4 GHz band, with the name and password from your `.env`.
2. **Switch on the sensors.** They look for the hotspot for one minute. After that, each starts its own Wi-Fi network instead, and the phone can only reach one at a time. To search again, switch the sensor off and on.
3. **Choose your sensors in the app and connect.** If a sensor's accelerometer isn't calibrated yet, the app offers to do it first (see [Calibrate the accelerometers](#calibrate-the-accelerometers)).
4. **Take the setup readings.** The app walks you through the ones your sensors need:

   | Sensor | Move | What it tells the app |
   |---|---|---|
   | Hip | Stand tall and still | How the clip leans on your belt |
   | Hip | Hinge into your address posture and hold | How far round your waist the clip sits |
   | Club | Roll the grip back and forth in your fingers | Where the shaft runs through the sensor |

   You can skip a reading, but the numbers that depend on it will be rougher. Retake them whenever a sensor moves. If the club sensor hasn't moved since its last twirl, tap **Use last calibration** instead. If you twirl again, the app shows how far the result is from last time; with the sensor untouched, expect a degree or two.
5. **Pick your club, address the ball and hold still** for about 1.5 seconds. The phone buzzes when recording starts. Then swing.
6. **Step away** before the next swing, so the sensor knows to start over.

With both sensors on, your still hold at the hips starts both recordings, and a shared clock lines them up.

## Calibrate the accelerometers

Everything the app measures against gravity, such as posture, shaft angles and the swing plane, depends on the accelerometer reading true. A typical uncalibrated sensor can be off by a degree or two. Calibrate each sensor once; it saves the result in its own memory and keeps it after restarts.

1. Connect, then tap **Calibrate** on the sensor card. With both sensors, pick which one.
2. Take the sensor off your belt or club and rest it on a flat, steady table. If its case has no flat sides, calibrate before closing it up, with the sensor board taped squarely to a small box. The board doesn't need to sit square in the case afterwards.
3. For each of the six steps, turn the box so the named side faces straight up, let go, and tap **Measure**. The sensor needs a still second, and the dialog shows which side is up right now and how far it's tilted. Aim for close to 0°; more than 10° is turned down. The X and Y arrows are printed on the sensor board, and +Z is the side with the chips.
4. The sensor works out an offset and scale for each axis, checks they're plausible, and shows them.

The sensor corrects its own readings from then on, so swings recorded before and after calibration aren't directly comparable. Each saved swing notes the calibration in use in a `# accelcal` line at the top of its data. After calibrating the hip sensor, tap **Redo** on the stand check, because that reading uses the accelerometer.

## How far to trust the numbers

> **Hardware upgrade in progress:** the motion sensor (IMU) is being upgraded to a board that can withstand higher g-forces. The current ISM330DHCX measures up to 16 g, and the club sensor normally goes past that in the downswing. The app doesn't rely on the accelerometer while it's over the limit, so the numbers below still apply to the current board. This section will be updated once the new one has been tested.

None of these numbers have been checked against a launch monitor or motion-capture system yet. They're best for comparing your own swings and spotting changes, not for matching a coach's or a simulator's figures.

| Numbers | Trust | What they depend on |
|---|---|---|
| Tempo, swing times, order of hips and club | Highest | Mostly timing, so sensor placement matters little |
| Hip turn and rotation speed | High | Standing tall and still for the setup reading |
| Peak shaft speed | High, for the same club | The twirl, and the sensor staying put on the shaft |
| Swing plane, shaft at the top, shaft at address, backswing length | Good | The twirl and the accelerometer calibration |
| Hip bend and tilt | Good | Both hip setup readings and the accelerometer calibration |

In simulated swings with the twirl reading 2° off, plane and top-of-swing angles stayed within 3°, peak shaft speed within 3% and tempo within 0.15. Real swings add other errors, such as a sensor slipping, so don't read much into a difference of a few degrees between two swings. Look for a pattern over several.

**To get the best numbers:**

- Calibrate each accelerometer once.
- Fasten the sensors tightly, and redo the setup readings if one moves.
- Hold still at address. The app uses that moment to correct sensor drift before every swing.

**What the app leaves out or estimates:**

- **Face angle, clubhead speed and shaft lean at impact aren't shown.** A sensor strapped on by hand can't measure them closely enough to be useful. Each swing's raw data is saved, so they could be added later.
- **Shaft speed isn't clubhead speed.** It's how fast the shaft rotates, in degrees per second, so compare it only between swings with the same club.
- **Hand position is modeled.** The sensors can't see where your hands are, so the clubhead path in the replay is an illustration. The plane angles shown with it are measured.
- **Targets for the top of the swing** are starting points, not an established standard. Change them in [ClubCatalog.kt](app/src/main/java/com/example/rotationtracker/ClubCatalog.kt).

## Find your way around the code

App code is in `app/src/main/java/com/example/rotationtracker/`:

| File | What it does |
|---|---|
| `MainActivity.kt` | Main screen, connecting, recording and replay |
| `SwingAnalysis.kt` | Hip measurements |
| `ClubSwingAnalysis.kt` | Club measurements |
| `BodyMount.kt`, `ClubMount.kt` | Turn the setup readings into how each sensor is mounted |
| `AccelCal.kt`, `AccelCalDialog.kt` | The 6-position accelerometer calibration (the sensor does the maths and applies it) |
| `SwingPair.kt` | Lines up hip and club recordings of the same swing |
| `SensorKind.kt`, `SensorFinder.kt`, `WifiSessionManager.kt` | Find and connect to the sensors |
| `PreviewSwings.kt` | Generates the simulated swings |
| `*View.kt` | Custom charts and gauges |

The sensors are controlled over plain HTTP and send each swing as CSV. The endpoints and data format are documented at the top of each `New_` sketch. `arduino_project.md` is the original Bluetooth firmware, kept for reference; the app no longer uses it.

If a sensor misbehaves, open **Sensor log** in the app. The log usually survives a crash or restart, so it can show what led up to the problem.
