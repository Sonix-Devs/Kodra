# Discord presence

The desktop extension this port started from (discord-vscode 5.9.2) publishes an activity by
opening the local Discord IPC socket with `discord-rpc` from the extension host. A phone has
no such socket and no Discord desktop client, so the transport is the only thing that
changes:

```
editor events → kodra-discord-presence (extension)
             → loopback channel: $PREFIX/etc/kodra/presence-port + presence-secret
             → DiscordPresence.kt (app process)
             → Discord Social SDK (discord_partner_sdk.aar, reflection)
             → Discord
```

## What is built, and works without the owner

| Piece | Where | State |
| --- | --- | --- |
| Activity logic: file/workspace name, language image, idle timeout, elapsed time, hide-file-names, enable/disable, on-change publishing | `kodra/extensions/kodra-discord-presence` | Built; 5 device-free tests |
| Transport: authenticated loopback channel with a fresh 32-byte secret per launch | `PresenceChannel.kt` | Built; same pattern as the git credential channel |
| SDK adapter: client creation, `setActivity`, `clearActivity`, status reporting | `DiscordPresence.kt` | Built; reached by reflection so the build compiles without the AAR |
| Channel start/stop with the foreground service | `KodraService.kt` | Built |
| Build hook: `app/libs/discord_partner_sdk.aar` is used when present | `app/build.gradle.kts` | Built |
| Settings: `discord.applicationId` in `local.properties` or `KODRA_DISCORD_APPLICATION_ID` | `app/build.gradle.kts` → `BuildConfig.DISCORD_APPLICATION_ID` | Built; empty by default |

Without either half the channel still starts and answers
`{"sdk":"missing","applicationId":"missing","connected":false,"reason":"…"}`. The extension
shows one message and keeps running, so the moment the two files appear the presence starts
working with no code change.

## What is blocked on the owner

1. **`discord_partner_sdk.aar`** — the Discord Social SDK is not redistributable. Drop it into
   `kodra/android/app/libs/discord_partner_sdk.aar`; the Gradle file picks it up and
   `DiscordPresence.sdkAvailable()` becomes true.
2. **The Discord application id** — set `discord.applicationId=<id>` in `local.properties`.
   The activity's image keys (`kotlin`, `typescript`, `go`, …) must be uploaded to that
   application as rich-presence assets; the extension's mapping is in
   `LANGUAGE_IMAGES` in `extension.js`.

The reflection call sites assume the Social SDK's `com.discord.socialsdk.DiscordClient` /
`Activity` / `ActivityAssets` class names and `create(String, Context)`,
`updateActivity(Activity)`, `clearActivity()` methods. If the AAR the owner provides uses
different names, `DiscordPresence.kt` is three constants and three call sites — and
`status` reports the failure rather than crashing the app.

## What is *not* a port of the upstream file

The upstream repository publishes no tags or releases (`iCrawl/discord-vscode` has none at the
time this was written), so 5.9.2's source could not be fetched to port line by line from this
environment. The behaviour above is the feature set the extension documents — activity type,
file and workspace naming, language icons, idle detection, elapsed time, button/toggle — and
the payload keeps the same field names the Discord activity API uses. If the owner supplies
the 5.9.2 vsix or source, the diff against `extension.js` is the review.

## Evidence

`node kodra/extensions/test/run-tests.cjs` (also a step in the Android workflow) covers:

- activity shape for an edited file: `details`, `state`, image key and start timestamp
- idle wording, hidden file names, and the absent timestamp when elapsed time is off
- unknown language → `text`, TypeScript React → `react`
- activation sends the first activity to the channel
- a wrong secret is refused **and** reported to the user exactly once
