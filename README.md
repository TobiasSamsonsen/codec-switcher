# Codec Switcher

Android 13+ app that applies a saved Bluetooth codec, sample rate, bit depth and LDAC bitrate for
each audio device when it connects, and shows the configuration currently in use. No root needed.

## Download

Get the APK from the [latest release](https://github.com/TobiasSamsonsen/codec-switcher/releases/latest) and
open it on the phone. Android asks you to allow installs from your browser or file manager the first time.

Tested on a Pixel 11 Pro (Android 17) with WH-1000XM4 headphones. Other phones may differ, see [Limits](#limits).

## Use

1. Install and allow Bluetooth access.
2. Connect the headphones and tap **Link device**. Android requires this link once per device.
3. Open the device under **Devices**, choose settings, and tap **Save and apply**.

## Connection health (optional)

Shows the estimated sent bitrate, dropouts and lost packets. It reads
Android's Bluetooth diagnostic report, which needs a one-time setup on the phone:

1. Connect to Wi-Fi and tap **Set up on this phone** in the app.
2. In Developer options, turn on **Wireless debugging**, open it, and tap **Pair device with pairing code**.
3. Type the code into the app's notification, leaving the dialog with the code open.

Then turn Wireless debugging off again. The app uses it for the one command below and keeps no key, so
you can also forget "CodecSwitcher" under its paired devices. This is the only reason the app has the
internet permission. To use a computer instead:

    adb shell pm grant app.codecswitcher android.permission.DUMP

**Test connection** runs LDAC at its highest bitrate while you play music and move around, then
suggests a bitrate. If the best one is borderline, it offers a choice of sound quality or stability.

**Drop history** keeps daily dropout totals per device and bitrate for 90 days. It records in the
background, reading Android's running counters every 5 minutes while music plays and when it stops.

Undo the grant with `pm revoke`. Uninstalling the app also removes it.

## Build

Needs JDK 17+ and the Android SDK (platform 37.2, NDK 29.0.14206865, CMake 3.31.6).

    ./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
    adb install -r app/build/outputs/apk/release/app-release.apk

The release build is shrunk and optimized. It is signed with your debug key unless
`codecSwitcher.storeFile` and `codecSwitcher.password` are set in `~/.gradle/gradle.properties`.
Android only installs an update signed with the same key, so uninstall the downloaded version before
installing your own build.

## Limits

- It uses hidden `BluetoothA2dp` methods, so some manufacturers' software may block it, and it is
  unlikely to be accepted on Google Play.
- Bitrate can only be chosen for LDAC. Displayed bitrates are nominal values for the reported
  settings. Connection health adds an estimate of the rate actually sent, for LDAC only.
- Connection health relies on an unofficial report format that an Android update could change. It
  counts losses on the phone, not radio retries or losses inside the headphones.
- LDAC's encoder only picks up a new bitrate when it restarts, so the app briefly switches sample rate
  to force that. The sound cuts out for about 1.5 seconds (Pixel 11 Pro with WH-1000XM4).
- It handles classic Bluetooth audio (A2DP), not LE Audio.
- Profiles apply on connection or when a device becomes the active output. Later manual changes in
  Developer options are left alone.

## Code

- `Codecs.kt`: codec values and the rules for matching a profile to a device (unit tested)
- `A2dpApi.kt`: the only code touching hidden APIs
- `CodecMonitor.kt`: tracks devices, applies profiles, confirms the result
- `LinkStats.kt`, `LinkMonitor.kt`: connection health (parsing and maths are unit tested)
- `StabilityTest.kt`, `Advice.kt`: connection test and how it picks a bitrate (unit tested)
- `DropRecorder.kt`, `History.kt`: background recording and daily totals (totals are unit tested)
- `AdbSetup.kt`, `SetupService.kt`: on-phone setup and its notification
- `AdbClient.kt`, `AdbKey.kt`, `cpp/spake2.c`: the parts of adb that setup needs (keys are unit tested)
- `MonitorService.kt`: background service, notification, connection receiver
- `ui/`: Material 3 Compose screens

## License

[MIT](LICENSE). The app includes [BoringSSL](https://github.com/google/boringssl) (Apache 2.0) for adb's
pairing key exchange. The on-phone setup was modelled on [Shizuku](https://github.com/RikkaApps/Shizuku)
(Apache 2.0).
