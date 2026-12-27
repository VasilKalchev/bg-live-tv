# BG live TV

An Android TV app that plays free Bulgarian channels from the broadcasters' own web streams, in one place and with one
remote. Without it, each channel lives on its own website.

![The controls: programme, timeline, Pause, Channels, Guide, Subtitles and Settings](docs/screenshots/controls.jpg)

- 20 channels, among them BNT 1 to 4, bTV, Nova, Bulgaria ON AIR and Euronews Bulgaria. DW and France 24 are hidden
  until you show them.
- Guide for today and tomorrow, with reminders.
- Pause, rewind and playback speed. **[Long rewinding needs work](#known-problems).**
- Automatic subtitles on BNT 1. Quieter or skipped ads on bTV.
- The channels also show in the TV's own channel app and on the home screen, if the TV supports it.
- Bulgarian and English. No account, no tracking of its own.

| Channels | Guide |
| --- | --- |
| ![The channel list with what is on now](docs/screenshots/channels.jpg) | ![The guide: every channel, and one channel's programmes](docs/screenshots/guide.jpg) |

| Settings | Arrange or hide channels |
| --- | --- |
| ![The settings](docs/screenshots/settings.jpg) | ![The channel order, with DW and France 24 hidden](docs/screenshots/arrange.jpg) |

The app starts in Bulgarian. To switch to English, open "Настройки" and change "Език (Language)".

## Known problems

- **The recording that lets you rewind needs work.** Broadcasters keep little video (BNT about 30 seconds), so the app
  can record the channel you are watching to the TV's storage, up to 180 minutes. Treat this as unfinished. It is off
  until you choose a length under "Pause and rewind" in the settings. If a channel then stutters or fails, set it back to
  "Short". Help with [`TimeshiftRecorder.kt`](app/src/main/java/io/github/vasilkalchev/bglivetv/TimeshiftRecorder.kt)
  is welcome.
- bTV isn't recorded. It rewinds within what its own stream keeps, and that can fail during a long ad break.
- Streams belong to the broadcasters and can stop or move at any time.

## Tested on

| Device | Android | App | What was tested |
| --- | --- | --- | --- |
| TCL C635 (Google TV) | 11 | 1.24 | Everything, in daily use |
| Android emulator (phone image) | 16 | 1.25 | Clean install, the app's own screens, BNT 1 and bTV |

Other TVs are untested. The app needs Android 7.0 or newer. If you try it on another device, please add a row.

## Installing the app

You need the TV's IP address, and a computer with [adb](https://developer.android.com/tools/adb).

1. [Turn on debugging on the TV](docs/installation.md#turning-on-debugging).
2. Download `bg-live-tv.apk` from the [releases page](https://github.com/VasilKalchev/bg-live-tv/releases).
3. Install it:

   ```sh
   adb connect TV_IP:5555
   adb install -r bg-live-tv.apk
   ```

4. Open BG live TV on the TV. The first channel starts.

To get updates without a computer, add `https://github.com/VasilKalchev/bg-live-tv` as an app in
[Obtainium](https://github.com/ImranR98/Obtainium). This is not tested with BG live TV yet.

On a TCL TV, [one more step](docs/installation.md#adding-the-channels-on-a-tcl-tv) adds the channels to the TV's own app. To
build the app yourself, see [Building from source](docs/installation.md#building-from-source).

## Documentation

| | |
| --- | --- |
| [Usage](docs/usage.md) | The remote, the settings, the TV's channel list, Home Assistant, common problems |
| [Installation](docs/installation.md) | Install, update, build and release |
| [Architecture](docs/architecture.md) | Components, and what happens when you change the channel |
| [Structure](docs/structure.md) | Where things are in the repository |
| [Decisions](docs/decisions.md) | Why it is made this way |
| [Testing](docs/testing.md) | Unit tests, and what to check on a TV |
| [AGENTS.md](AGENTS.md) | Principles and rules for contributors and their coding agents |

Made with Kotlin, Android Views and [Media3](https://developer.android.com/media/media3). bTV's ads use Google's IMA SDK.
Much of the code was written with AI tools.

## License

MIT, see [LICENSE](LICENSE). It covers this code, not the streams, channel names and logos, which belong to the
broadcasters. The app is not affiliated with them.
