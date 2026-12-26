# PvP Analysis Recorder (Minecraft 1.21.11, 26.1.2, 26.2; Fabric, client only)

## Build
- GitHub (no installs): upload this folder to a new repo, including `.github`, open Actions, download `mod-<your version>`.
- Local: install JDK 25 and Gradle 9.4.1, run `gradle build -Pmc=26.2` (or 26.1.2, 1.21.11; 1.21.11 needs JDK 21), take the jar from `build/libs`.

## Install
Video is off by default to keep the game smooth; set "video": true in the config to enable it.
Put the jar and Fabric API in `.minecraft/mods`. Install ffmpeg (Windows: `winget install ffmpeg`),
or set `ffmpegPath` in `config/pvp-analysis.json` to the full path of ffmpeg.exe. Without it you get JSON only.
Edit the config while the game is closed.

## Schema (version 1)
Files go to `.minecraft/debrief`.
`fight-<startEpochMs>-<id>.json` and `.mp4` share a name. Event `t` is milliseconds from the start of the video.
Top level: schemaVersion, id, startEpochMs, durationMs, combatStartMs, result, lossDetection, gamemode, server,
opponent, finalHealth, cause, video, videoError, events[].

Event types: hit_attempt, swing_miss, self_health, opponent_health, sprint, potion_throw_or_start,
use_start, use_end, sample. Ignore unknown types and fields.

## Limits
- A hit_attempt is confirmed by a following opponent_health drop. Some servers hide opponent health.
- Damage attribution and `cause` depend on what the server sends.
- `opponent` is the last player you fought. Very fast double clicks within one tick count once.
- No audio. Video is at most 10 FPS and 640x360. Disconnecting discards the current fight.
