# Usage

## Using the remote

| Button | With nothing open |
| --- | --- |
| UP, DOWN | Next and previous channel |
| LEFT, RIGHT | Seek 10 seconds, or faster while held |
| OK | Opens the controls with Pause selected, so OK twice pauses. Resumes when paused |
| 0 to 9 | Goes to that channel |
| BACK | Leaves the app |

These work too, if the remote has them and the TV passes them on: CH+ and CH-, play, pause, rewind, fast forward, next
and previous (channel), MENU (settings), GUIDE, INFO and subtitles. Nothing needs them.

In the controls, DOWN shows the other channels with recent pictures. The controls close after 8 seconds, except while
paused.

## Browsing the guide

UP and DOWN choose a channel. LEFT and RIGHT choose now, or an hour between 19:00 and 23:00 today or tomorrow. OK goes to
the channel's programmes, where OK switches to the one that is on or sets a reminder for a later one.

Reminders only show while the app is open.

## Changing the settings

| Setting | Values |
| --- | --- |
| Subtitles | BNT 1 only. Made automatically by BNT, so with mistakes |
| Pause and rewind | "Short" (default) is only what the channel keeps. 5 to 180 minutes records to the TV's storage, about 0.6 GB for 30 minutes. This recording [needs work](../README.md#known-problems) |
| Skip ads (bTV) | On by default. Needs you to be a few minutes behind live, because ads on air can't be skipped |
| Ad volume (bTV) | Normal, 50%, 25% (default) or muted |
| Speed | 0.25x to 2x. Goes back to 1x when you catch up with live |
| Arrange or hide channels | OK picks a channel up and puts it down. LEFT and RIGHT hide or show it |
| Language | Bulgarian (default) or English |
| Remote control help | The card from the first run |
| Technical details | Playback numbers over the video, in English |

DW and France 24 are hidden at first, because they aren't Bulgarian. Once you hide or show any channel, the app keeps your
own choice.

## Watching in the TV's own channel app

See [Installation](installation.md#adding-the-channels-to-the-tvs-own-app). The TV shows the same channels in the same order as the app.
What works there depends on the TV. On a TCL:

- Pause and rewind don't work, because TCL offers them only for its own tuner.
- Subtitles follow the setting in BG live TV. The subtitles button does nothing.
- After you show a hidden channel again, TCL's list is empty until you open Input > Streaming, select BG live TV and press
  OK. Hiding a channel doesn't do this.
- If a name or logo is wrong after a new install, restart the TV.

## Tuning from Home Assistant or adb

To open the app on a channel, run this command. The name is the one in the channel list, and hidden channels don't work:

```sh
adb shell "am start -a io.github.vasilkalchev.bglivetv.TUNE --es channel 'BNT 1'"
```

Play, pause, next and previous work through the media controls. Next and previous change the channel.

## Fixing common problems

| Problem | What to do |
| --- | --- |
| bTV doesn't start, the others do | An ad blocker in your network's DNS probably blocks `imasdk.googleapis.com`. Allow it |
| Stuttering, or errors after pausing or rewinding | Set "Pause and rewind" to "Short" |
| Black screen in TCL's channel app | Do [step 1 for TCL TVs](installation.md#adding-the-channels-on-a-tcl-tv) |
| No guide for a channel | It comes from free guide sites, which sometimes fail. The app tries again by itself |
| The guide is old after a force stop | Open the app once. A force stop also cancels the regular download |
