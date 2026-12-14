# OBD Alerts

Android app for monitoring OBD-II sensor data and showing vehicle alerts.
The live dashboard includes a speed dial, engine and sensor cards, rolling
voltage, RPM and accelerator-pedal graphs, visible sensor-polling progress, and
a complete list of ECU readings and warnings.

## Requirements

- Android Studio with Android SDK Platform 34 and Platform Tools installed
- JDK 17 (Android Studio's bundled JDK is suitable)
- Android 8.0 (API 26) or newer for device testing

The Gradle wrapper downloads Gradle 8.9 on its first run.

## Build

From PowerShell:

```powershell
.\gradlew.bat assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Test on an emulator

Create and start an API 34 emulator in Android Studio's Device Manager, then run:

```powershell
.\gradlew.bat connectedDebugAndroidTest
```

The instrumentation smoke test opens the dashboard and checks that its vehicle
graphics, monitoring actions, and initial empty state are visible.

## Android Auto

The app declares an Android for Cars App Library service in the IoT category.
The car screen uses Android Auto's approved list templates; the phone-only
gauges and voltage graph are not rendered on the car display.

To test a debug build, install it on a phone with an up-to-date Android Auto app,
enable Android Auto developer mode, start its head-unit server, and install the
**Android Auto Desktop Head Unit** from Android Studio's SDK Tools. With the
phone connected by USB, run:

```powershell
adb forward tcp:5277 tcp:5277
```

Then launch `desktop-head-unit.exe` from
`<Android SDK>\extras\google\auto`. See the [official DHU guide](https://developer.android.com/training/cars/testing/dhu)
for setup details.

A locally sideloaded APK may not appear in a real vehicle's Android Auto app
launcher. Android Auto's "unknown sources" option does not apply to apps built
with the Car App Library; distribution to real vehicles requires a trusted
source and Google Play approval for the declared car-app category.

The app displays standardized OBD-II data exposed by the vehicle's engine ECU.
Vehicles differ in which PIDs they support; unmapped standard PIDs are shown as
raw bytes, and manufacturer-specific data or live ABS/airbag module sensors
require vehicle-specific diagnostic support.
Tap a sensor row, metric card, gauge, or graph to step through its live value,
Mode 01 PID and decoding formula, then the adapter's raw ECU reply and a
timestamped session history (up to 60 replies per PID). ECU response headers
are shown when provided by the adapter. The history is kept in memory for the
current OBD connection and resets when a new connection starts; it is not
written to disk.
The live sweep shows completed PID reads and readings returned by the ECU.
RPM and pedal graphs populate only when the ECU reports those sensors. The
read-only module scan shows progress across its 512 diagnostic addresses; this
is address progress, not an estimate of remaining time.

## Logs and warning history

Sensor snapshots are saved every few seconds to a daily CSV. Warning events
such as low control-module voltage are recorded immediately when they first
appear, even between snapshots. Open **Warning history** in the app to review
the last 30 days or share today's warning log. Logs stay in the app's private
storage and are pruned after 30 days.

## Test on a physical Android phone

1. Enable Developer options and USB debugging on the phone.
2. Connect it over USB and accept the debugging authorization prompt.
3. Confirm it is listed as `device` (not `unauthorized`):

   ```powershell
   adb devices
   ```

4. Install and launch the debug app:

   ```powershell
   .\gradlew.bat installDebug
   adb shell am start -n com.example.obdalerts/.MainActivity
   ```

5. Run the instrumentation test on the connected phone:

   ```powershell
   .\gradlew.bat connectedDebugAndroidTest
   ```

If an emulator and phone are both connected, Gradle runs the connected test
against both. The smoke test does not require an OBD adapter; validating live
Bluetooth data still requires a paired, compatible adapter and a vehicle.

## Continuous integration

The GitHub Actions workflow builds the debug APK, runs unit tests, and runs the
instrumentation smoke test on an API 34 emulator. The APK is uploaded as a
workflow artifact.
