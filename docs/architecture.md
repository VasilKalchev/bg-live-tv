# Architecture

One activity, `MainActivity`, shows the video. The controls, side panel, guide and help are views over it, so the channel
keeps playing. There is no server: the app talks to the broadcasters, the guide sites and, for bTV, Google's ad service.

```mermaid
flowchart LR
    B[Broadcasters] --> R[StreamResolver, StreamCache]
    G[Google ad session] --> D[DaiSession]
    R --> T[TimeshiftRecorder]
    T --> M[MainActivity: player and screens]
    R --> M
    D --> M
    R --> I[BgTvInputService]
    D --> I
    E[Guide sites] --> S[EpgSources, GuideStore]
    S --> M
    S --> C[TvChannelSync]
    C --> A[TV's own channel app]
    A --> I
    S --> H[HomeRow: home screen]
```

## Changing the channel

1. `MainActivity.loadChannel` stops the player and the previous recording, and shows the new channel's logo.
2. The stream's address is found, in one of three ways:
   - BNT, Nova, Bulgaria ON AIR, Bloomberg TV and Euronews: `StreamResolver` reads it from the broadcaster's player page.
     It has a token that expires.
   - bTV: `DaiSession` starts a Google ad insertion session.
   - The rest: a fixed address.
3. With "Pause and rewind" set to a length, `TimeshiftRecorder` downloads the video segments and writes a local HLS playlist, which the
   player opens once two segments are there. With "Short", the default, and always for bTV, the player opens the stream itself.
4. After the first picture, `StreamCache` finds the addresses of the next and previous channels, so they start faster.

Every load gets a number, and results for an older one are dropped. That makes fast channel changes safe.

When a stream fails, the app says so and tries again with a new address. Tokens are renewed before they expire.

## Recording

`TimeshiftRecorder` has its own thread. It polls the channel's playlist, saves new segments, and deletes the oldest when
the chosen length is reached or less than 300 MB of storage is free. The recording is deleted when the channel changes or
the app closes. This part [needs work](../README.md#known-problems).

## Guide

`EpgSources` merges free XMLTV files: the first source that has a channel gives its schedule, and the others add details
and later days. `GuideStore` keeps the result in a file, so the app has a guide at once. `GuideSyncJob` refreshes it twice
a day.

## The TV's channel app and home screen

`TvChannelSync` writes channels, logos and guide to Android's TV database. When the TV's channel app opens one,
`BgTvInputService` plays it with a player of its own, without recording. `HomeRow` publishes a card per channel to the home
screen.

## Saved data

Settings, order, hidden channels and reminders are in shared preferences. The guide, logos and recording are files in the
app's own storage. There is no database besides Android's own TV database.
