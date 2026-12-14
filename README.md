# OBD Alerts

Android app for monitoring OBD-II sensor data and showing vehicle alerts.
The live dashboard includes a speed dial, live RPM and pedal-position gauges,
a prominent coolant-temperature reading, rolling voltage and trend charts,
visible sensor-polling progress, and an active-alert panel with plain-language
messages. Sensor details have two levels: a readable explanation first, then
recent samples and optional raw ECU data.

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

The app reads standardized OBD-II powertrain data exposed by the vehicle's
engine ECU. It also explicitly polls RPM, coolant temperature, and pedal
position even when the ECU's supported-PID bitmap omits them; a value is shown
only when the ECU replies. Pedal position is not the same signal as throttle
plate position.

Unmapped standard PIDs remain visible as raw bytes. Steering angle, door
open/closed states, and reverse/parking-sensor distances are not standard
engine OBD-II signals; they require a Honda-capable adapter/protocol and data
that this app can read. The app does not infer or simulate these states. This
is especially relevant for a Honda City ZX 5th Gen: a generic ELM327-compatible
adapter may expose engine data without exposing the vehicle's body, steering,
or parking-assist modules. Adapter branding alone does not establish support
for those signals.

Tap a sensor row, metric card, gauge, or graph to see a plain-language
explanation, then open more details for recent samples and optional raw ECU
reply data. ECU response headers are shown when provided by the adapter.
Sensor history is kept in memory for the current OBD connection (up to 60
replies per PID) and resets on reconnection; it is not written to disk.
The live sweep shows completed PID reads and readings returned by the ECU.
The read-only module scan shows progress across its 512 diagnostic addresses;
this is address progress, not an estimate of remaining time.
The optional passive CAN capture listens for up to 60 seconds on the 29-bit
500 kbit/s protocol and shares timestamped raw frames; it sends no diagnostic
data requests. Body-network traffic may not be routed to the OBD connector, and
the capture alone does not identify Honda-specific signals.
The exported scan report explains each responding address, decodes readable
module part numbers and VINs, and describes stored-fault status flags in plain
language. Original ECU replies are retained next to their explanations so
technical details are not lost. Exact fault-code descriptions can depend on
Honda/module-specific reference data that the ECU does not include in its reply.

## Logs and warning history

Sensor snapshots are saved every few seconds to a daily CSV. Warning events
such as low control-module voltage are recorded immediately when they first
appear, even between snapshots. Module scans are saved as separate reports.
**Share today's logs** shares the available sensor CSV, warning log, and module
scan reports and passive CAN captures from today together. Open **Warning
history** to review the last 30 days or share today's warning log. Logs stay in
the app's private storage and are pruned after 30 days.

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
