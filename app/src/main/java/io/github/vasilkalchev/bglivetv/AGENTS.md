# Code

One package. `MainActivity` holds the player, the keys and what is open. The rest are helpers and views, and most
start with a comment that explains them. Read that before changing one.

| Part | Files |
|---|---|
| Channels and streams | `StreamResolver` (the channel list), `StreamCache`, `ChannelOrder` (order and hiding) |
| Pause and rewind | `TimeshiftRecorder`, `BarTimeline` |
| bTV and its ads | `DaiSession`, `AdWatcher`, `FreshPass` |
| Guide | `EpgSources` (guide sources, logos), `GuideStore`, `GuideSyncJob`, `GuideTimes`, `Reminders` |
| Screens | `PlayerBar`, `SidePanel`, `GuideView`, `TimelineView`, `RemoteView`, `Snapshots` |
| Outside the app | `TvChannelSync`, `BgTvInputService`, `TvSetupActivity`, `HomeRow` |

## Rules

- `Channel.name` is an ID. The saved order, hidden channels, guide, logos and the `TUNE` intent use it. Don't rename one.
- Use `ChannelOrder.channels()` for what the viewer sees. `StreamResolver.channels` ignores their order and hiding.
- The network and the TV database stay off the main thread. Players and views stay on it.
- Playback happens in two places: `MainActivity` and `BgTvInputService`. Check if a fix belongs in both.
- Interface texts come from resources, see `res/AGENTS.md`. The technical details stay in English.

## Adding or changing a channel

1. Add it at the end of `StreamResolver.channels`, so the numbers of the others stay. Note in a comment where the
   address comes from.
2. Add its guide IDs and logo to `EpgSources.meta`. Similar names can be another channel's guide, so compare a few
   programmes with the broadcaster's schedule.
3. Add a description in `TvChannelSync`.
4. If it isn't Bulgarian, add it to `ChannelOrder.HIDDEN_BY_DEFAULT`. That only reaches viewers who never hid or showed
   a channel.

## Streams

- Player pages need the broadcaster's own `Referer`, and some addresses carry a token that expires.
- BNT keeps about 30 seconds of video. `TimeshiftRecorder` makes longer pauses possible.
- BNT 1's subtitled feed gets nothing new for up to 22 seconds and then several segments at once, so it plays 40
  seconds behind live. It also repeats audio frames (`RepeatedAudioFix`).
- bTV is a Google ad insertion session per viewing. Ads are found by their address in the playlist, because Google's ad
  events repeat within a break or are missing. The ad library needs a clock that never goes back.
- bTV's segment addresses expire after about a minute. `FreshPass` works around that, but not while a break of over a
  minute is on air.

## Guide

- City TV, DSTV and Euronews BG get their guide only from open-epg, about a day ahead. If they go empty, it probably
  renamed its file or IDs again, as in 2026: see open-epg.com/app/guides.php.
- TV1 has no genres or posters, because its sources disagree on the schedule.
- `France24.bg` is the French channel's guide. Ours is the English channel, whose guide is in open-epg's Dutch file.
- If all sources go away, bnt.bg/program/bnt1 to bnt4 has 10 days of BNT's schedule in the HTML.

## Keys

With nothing open: UP and DOWN change the channel, LEFT and RIGHT seek, OK opens the controls with Pause selected, digits
pick a channel and BACK leaves. BACK in a panel or the guide returns to the controls. For half a second after the controls
close by themselves, a press still belongs to them.

## TVs

The devices that were tested are in `README.md`. Keep TCL workarounds behind `TvChannelSync.isTcl`.

- TCL's channel app gets our channels through Android's TV Input Framework. Other makers may not show them at all.
- It hides channels that its source setup hasn't seen. `TvChannelSync` then recreates all of them, and the viewer has to
  run the setup again.
- It offers pause and rewind only for its own tuner, so `onTimeShift*` in `BgTvInputService` would never be called.
- It blocks the TV input while our app isn't running, until the `APP_AUTO_START` app op is allowed (`docs/installation.md`).
- Channel IDs in `content://android.media.tv/channel/<id>` don't follow the order of the list. To find them, look for
  `setCurrentChannelAndNotify` in the log of `com.tcl.tv`.
- It opens its own menu on the GUIDE key, so the app never gets it.
- It ignores the subtitles button and never shows the "Open in BG live TV" card for our channels.
