# Decisions

| Decision | Why | Cost |
| --- | --- | --- |
| Play the broadcasters' own streams | Free, and no server to run or pay for | They change without notice, so each channel can break |
| Record on the TV for long rewinding | BNT keeps about 30 seconds of video | Uses storage, and starts only when you switch to the channel. Off by default, because it [needs work](../README.md#known-problems) |
| Android Views, one activity | The video never stops when a screen opens, and few views cost little on slow TVs | `MainActivity` is big |
| No Leanback library | The player, panels and guide are custom, over a playing video | Focus and keys are our own work |
| OK opens the controls, a second OK pauses | Everything can be found with one button. Google's TV guidelines ask for one OK to pause | One more press to pause |
| Bulgarian first, whatever the TV's language | The channels are Bulgarian | English speakers have to find the setting |
| Channels that aren't Bulgarian start hidden | They aren't what the app is for | They are easy to miss |
| Find bTV's ads by their address in the playlist | Google's ad events repeat within a break, or are missing in unsold ones | Breaks if bTV changes its addresses |
| Several guide sources, merged | Each one has gaps, and one renamed all its IDs in 2026 | More to download and match |
| Logos are downloaded, from one fixed commit | They belong to the broadcasters, and can't change by surprise | The first start needs the internet for them |

## Rewinding bTV

bTV's playlist lists about 30 minutes, but each segment's address expires after about a minute. `FreshPass` asks for older
segments with the newest pass in the playlist. This works around bTV's limit, and fails during an ad break of over a
minute, when no new passes arrive.

Recording bTV like the other channels would avoid both. It was not done because the recorder ignores the marks that bTV
puts between programme and ads, and ad skipping would have to recognize recorded ads.

## Not possible or not planned

- Pause and rewind in TCL's channel app: it opens them only for its own tuner (read in its code, 2026-12-25).
- Recording in TCL's channel app: it has no support for it (read in its code, 2026-12-24).
- Channels without a usable open stream (checked 2026-11-15): 7/8 TV (needs an account), Al Jazeera, Euronews
  international, SKAT, Magic TV, Nostalgia, Super Toons, Kanal 4.
