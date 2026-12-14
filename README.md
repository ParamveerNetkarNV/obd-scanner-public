# OBD Alerts

Android app for monitoring OBD-II sensor data and showing vehicle alerts.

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

The instrumentation smoke test opens the app and checks that its main monitoring
actions and initial empty state are visible.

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
