# Tests

Plain JUnit 4 on the computer, without a device, Robolectric or the network:

```sh
./gradlew testDebugUnitTest
```

- Test logic that is easy to get wrong: playlists, tokens, ad breaks, guide merging, times, channel order. Views and
  playback are checked on a TV or emulator.
- Android classes don't work here. Keep logic in functions that take plain values and don't need a `Context`, such as
  `ChannelOrder.visible`.
- Use short samples in the shape the server really sends, with tokens and IP addresses replaced by made-up ones.
- A fix for a parsing or timing bug comes with a test that fails without it.
- Name a test after the behavior: `neverHidesEverything`.
