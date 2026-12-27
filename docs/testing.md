# Testing

## Running the unit tests

```sh
./gradlew testDebugUnitTest
```

They use JUnit 4 and run on the computer, without the network. They cover channel order and hiding, stream caching, the
recorder's starting point, bTV's ad breaks and passes, repeated audio frames, guide merging and times, and the timeline.
There are no automated tests for screens or playback.

## Testing on a device

The devices that were tested are listed in the [README](../README.md#tested-on). When you test on another device, or a new
version on a listed one, update that table: device, Android version, app version, and what you tried.

After a change to playback, keys or screens, check at least:

- A BNT channel, bTV and a channel with a fixed address (such as TV1) start, and fast channel changes work.
- Pause for a few minutes and resume, rewind, and go back to live. Try it with "Pause and rewind" on and on "Short".
- BNT 1's subtitles.
- bTV through a whole ad break.
- Every screen can be reached and left with the arrows, OK and BACK, in both languages.
- On a TV whose channel app shows our channels: they are listed, play and have a guide.

An emulator needs `-dns-server 1.1.1.1` if your network's DNS blocks Google's ad servers, or bTV won't start.

TCL's TVs leave the video out of screenshots, and return an empty picture while TCL's channel app is open. `adb logcat`
shows what happens there.
