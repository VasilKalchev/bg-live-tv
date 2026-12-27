# Installation

## Turning on debugging

1. On the TV, open Settings > System > About and press OK on the build entry 7 times. This unlocks Developer options.
2. In Settings > System > Developer options, turn on USB debugging or network debugging. Names differ between TVs.
3. Find the TV's IP address in its network settings.

## Installing and updating

You need an Android TV with Android 7.0 or newer, and [adb](https://developer.android.com/tools/adb) on a computer in the
same network.

1. Download `bg-live-tv.apk` from the [releases page](https://github.com/VasilKalchev/bg-live-tv/releases).
2. Connect and install. The first time, accept the debugging prompt on the TV:

   ```sh
   adb connect TV_IP:5555
   adb install -r bg-live-tv.apk
   ```

3. Open BG live TV. The first channel starts, next to a card that explains the remote.

To update, install the new APK the same way. Your settings stay. On the TCL C635, an update can restart the TV's Android,
which takes about a minute.

[Obtainium](https://github.com/ImranR98/Obtainium) can check for updates and install them on the TV without a computer. Add
`https://github.com/VasilKalchev/bg-live-tv` as an app in it. This is not tested with BG live TV yet.

If adb reports `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed app has another signing key. Uninstall it first, which
also deletes its settings:

```sh
adb uninstall io.github.vasilkalchev.bglivetv
```

## Adding the channels to the TV's own app

This is optional. BG live TV offers its channels to the TV through Android's TV Input Framework. The TV maker decides
whether the TV's channel app shows them.

### Adding the channels on a TCL TV

1. TCL stops apps from starting in the background, which gives a black screen or "unable to play this channel". Allow BG
   live TV to start. The permission survives updates, but you have to repeat this after an uninstall:

   ```sh
   adb shell cmd appops set io.github.vasilkalchev.bglivetv APP_AUTO_START allow
   ```

2. On the TV, open Input > Streaming, select BG live TV and press OK.

## Building from source

You need JDK 17 or newer and the Android SDK with platform 36. Set `ANDROID_HOME`, or `sdk.dir` in `local.properties`.

```sh
git clone https://github.com/VasilKalchev/bg-live-tv.git
cd bg-live-tv
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/bg-live-tv-release.apk
```

Your build is signed with your own debug key, so it can't update an app from the releases page. Uninstall that one first.

## Making a release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Put the release key's details in `keystore.properties` in the project root. Git ignores this file:

   ```properties
   storeFile=/path/to/release.jks
   storePassword=...
   keyAlias=...
   keyPassword=...
   ```

3. Run `./gradlew testDebugUnitTest assembleRelease` and [test the APK on a device](testing.md#testing-on-a-device).
4. Commit, then create a GitHub release with a tag such as `v1.25`. Attach the APK as `bg-live-tv.apk`.

Back up the release key. Android accepts an update only with the same key, so a lost key means that everyone has to
uninstall the app to get the next version.
