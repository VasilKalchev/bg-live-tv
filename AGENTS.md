# BG live TV

An Android TV app that plays free Bulgarian channels from the broadcasters' own web streams, with its own guide and
long pause and rewind. It is used from the couch, with a remote, by people who have not read the code.

More detail for the part you are changing:

- `app/src/main/java/io/github/vasilkalchev/bglivetv/AGENTS.md`: code map, streams, players, TCL quirks
- `app/src/main/res/AGENTS.md`: texts in two languages, layouts, colors
- `app/src/test/AGENTS.md`: what to test and how
- `docs/`: architecture, decisions, usage, testing

## Principles

1. **Video first.** The app opens on a playing channel, and the interface gets out of the way.
2. **Discoverable by remote.** Nothing important depends on a hidden key, a long press or a button some remotes lack.
   UP, DOWN, LEFT, RIGHT, OK and BACK must be enough. No touchscreen or pointer is assumed.
3. **The app stands on its own.** The TV's channel list and home screen row are extras, never the only place a feature
   works.
4. **Honest about flaky streams.** Streams expire, move and stop, so loading and errors are normal states. Say what
   happened and what the viewer can do, in plain words. Causes and codes go in the log and the technical details.
5. **Both languages are first class.** Bulgarian is the default and English is a setting. Texts fit in both.
6. **Bulgarian channels first.** Other channels are allowed, but hidden until the viewer shows them.

## Choices to keep

- Kotlin and Android Views with Media3. No Compose, Leanback library or dependency injection framework.
- Few dependencies. Ask before adding one.
- Android 7.0 (API 24) and newer. Newer APIs need a version check.
- The recording behind long rewinding (`TimeshiftRecorder`) is unfinished. Don't build more on it before it is solid.
- At most two players at a time: the channel, and a silent one for the pictures of the other channels.
- No accounts, analytics or server of our own.

## Build and check

Needs JDK 17 or newer and the Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`, which stays out of git).

```sh
./gradlew testDebugUnitTest assembleRelease
```

Both have to pass. `lintDebug` is not a gate: it fails on Media3's opt-in markers and on genre constants. Don't add new
kinds of errors.

Published APKs are signed with the author's key. Your own builds use your debug key, so they don't install over a published
one. `docs/installation.md` explains signing and releases.

For changes to playback, keys or layout, also try the app on an Android TV or an Android TV emulator, and say in the
pull request what you tried. `docs/testing.md` has a list. Add the device to "Tested on" in `README.md`, or update its
row. bTV needs Google's ad servers, which ad blocking DNS stops. For an emulator,
`-dns-server 1.1.1.1` gets around that.

## Changes

- Keep a change to one subject, and match the style of the code around it.
- Comments say why, above all for workarounds: what the stream or the TV does wrong, and what was measured.
- Don't guess about streams, guide IDs or TVs. Check, and say what you could not check.
- Commit subjects say what changes for the viewer, such as "Fix bTV's ad counter flickering during a break". The body
  explains the cause.
- Plain, short English in code, comments and docs.
- No personal data, home network addresses, keys or tokens in the repository.
- Update the `AGENTS.md` next to the code, `README.md` and `docs/` when a change makes them wrong.
