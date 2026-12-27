# Installation

## Requirements

- JDK 17 or newer
- The Android SDK with platform 36, found through `ANDROID_HOME` or `sdk.dir` in `local.properties`
- [adb](https://developer.android.com/tools/adb), and an Android TV with Android 7.0 or newer

Gradle comes with the repository. There is nothing else to configure, and there are no keys.

## Build

```sh
git clone https://github.com/VasilKalchev/bg-live-tv.git
cd bg-live-tv
./gradlew testDebugUnitTest assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`. It is signed with your computer's debug key
(`~/.android/debug.keystore`). Keep a copy of that file: an APK signed with another key can't update the app.

## Install

1. On the TV, turn on Developer options (press OK on the build entry in Settings > System > About 7 times) and then USB
   or network debugging. Names differ between TVs.
2. Find the TV's IP address in its network settings, then run:

   ```sh
   adb connect TV_IP:5555
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

3. Open BG live TV. The first channel should start, next to a card that explains the remote.

To update, install the new APK the same way. The settings stay.

On the TCL C635, an update can restart the TV's Android, which takes about a minute.
`INSTALL_FAILED_UPDATE_INCOMPATIBLE` means that the APK has another key: uninstall the app first, which also deletes its
settings.

## The TV's own channel app

Optional. The app offers its channels to the TV through Android's TV Input Framework. TV makers choose whether their
channel app shows them.

### TCL TVs

1. TCL stops apps from starting in the background, which gives a black screen or "unable to play this channel". Allow it
   once. It survives updates, but not a new install:

   ```sh
   adb shell cmd appops set io.github.vasilkalchev.bglivetv APP_AUTO_START allow
   ```

2. Open Input > Streaming, select BG live TV and press OK.
