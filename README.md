# Kodra

Kodra is a native Android application that runs the Visual Studio Code workbench on the
device. It is not a website, a remote workspace or a browser tab: a Kotlin shell starts a
local VS Code server on `127.0.0.1` and renders the real browser workbench in a full-screen
`WebView`, while a Termux-style bootstrap under the app's private storage provides the
POSIX environment (bash, git, node, python, clang…) the workbench expects.

Kodra is based on [Code - OSS](https://github.com/microsoft/vscode) and keeps its MIT
license. It is distributed through GitHub Releases, never the Play Store.

- Package / namespace: `dev.sonixdevs.kodra`
- Bootstrap prefix: `/data/data/dev.sonixdevs.kodra/files/usr`
- Default projects folder: `/storage/emulated/0/Kodra`

## Status

Statuses are the only ones used in this repository: **Done (evidence: …)** means a CI run
or an executed test backs the claim, **Scaffolded, unverified** means the code exists and
no build has exercised it, **Blocked on owner** means it needs a secret, a device or a
decision from the owner.

| Area | Status | Evidence |
| --- | --- | --- |
| Product identity, Microsoft-service gating (`product.json`) | Done (evidence: run 46038357337) | `kodra-reh.yml` asserts the packaged product has `enableTelemetry: false`, no `extensionsGallery`/`agentSdks`/`telemetryConnectionString`/`aiConfig`, an empty `cliDownloadUrlBase`, and no tunnel metadata |
| Linux ARM64 REH + REH-web packages | Done (evidence: run 46038357337) | Both jobs succeeded: packages built and asserted, then each server started on a native ARM64 runner and checked for loopback bind, port-0 handoff and token enforcement |
| Android debug APK | Done, and it launches (evidence: run [46934676591](https://github.com/Sonix-Devs/Kodra/actions/runs/46934676591)) | `assembleDebug`, the bundle unit tests, the extension tests and the APK payload check succeed; `kodra-debug-apk` is 166,379,002 B. The payload's digest is verified from the APK's own bytes, and the reassembled server archive is listed to prove every pinned extension is inside it. A second job installs that APK on an API 33 emulator, starts `MainActivity`, waits for the process, and fails on `FATAL EXCEPTION` or a rejected WebView origin rule — it is green and carries no warnings |
| Launch on a real device | Done for the first-run path (evidence: owner's Xiaomi tablet, 2026-11-27) | The first device launch died in `WebViewCompat.addWebMessageListener` because `http://127.0.0.1:*` is not a legal origin rule. The listener is now registered immediately before `loadUrl` with the exact `http://127.0.0.1:<bound port>`, falling back to `*` only for a provider that refuses the literal, with `OriginRule` rejecting every other `sourceOrigin`. Remaining device checks: `docs/DEVICE_TEST.md` |
| Crash safety net and on-screen failure | Done (evidence: run 46934676591) | `CrashReporter` installs an uncaught-exception handler in `KodraApp`, writes the stack trace to the app's external files dir and (best effort) `/storage/emulated/0/Kodra/crash.log`, and the next launch opens on that text with a Copy button. First-run unpack and server start report progress through `KodraService` broadcasts to the overlay, and a failure replaces it with the cause instead of killing the process |
| Bionic Node + Termux-style bootstrap | Partly done (evidence: run 46691210285) | zlib, bash 5.2.37, git 2.47.1, node 24.22.1 and node-pty build from pinned sources and execute inside Android's userland: the probe reports `PTY_OK pty=1.52.1`, `arm64 android uv=1.52.1`, a git round-trip, and the smoke run logs `node runs` from inside the chroot. The REH server itself still exits before it binds there — that is the open bootstrap item, tracked in `PORTING_NOTES.md`, not the mount (which is fixed) |
| Terminal (xterm.js + node-pty) | Partly done (evidence: run 46691210285) | The bionic `node-pty` allocates a real PTY and round-trips bytes in the CI userland, and the APK packaging swaps it into the REH package in place of the glibc prebuild. The app's own terminal has **not** been opened on a device (`docs/DEVICE_TEST.md` step 4) |
| Built-in Git on the bundled `git` | Partly done (evidence: run 46691210285 for the binary) | git 2.47.1 runs in the CI userland; `GitBridge` sets `safe.directory`, and a credential helper hands git the Keystore-held token over a loopback channel. Source Control/Timeline in the app are device checks |
| GitHub sign-in (Device Flow + Keystore + `github` provider) | Scaffolded, unit-tested, unverified on a device | `DeviceAuthFlow`/`GithubAuth`, the `github` authentication provider extension and the credential channel pass their tests (13/13). A live Device Flow needs an OAuth client ID (**blocked on owner**) and a device |
| Bundled extensions | Done for what is bundled (evidence: run 46934676591) | 8 Marketplace-free extensions pinned by tag and sha256 (`prettier`, `material-icon-theme`, `LiveServer`, `go`, `clangd`, `errorlens`, `biome`, `basedpyright`) plus the 3 Kodra extensions; the payload job asserts each one is present in the server archive and that the upstream `github-authentication` is not. Licences reviewed in `docs/EXTENSIONS.md` |
| Python | Blocked: no bionic interpreter | Analysis is covered by `basedpyright`, which runs on the bundled node. Running and debugging Python needs a CPython built for bionic (`docs/EXTENSIONS.md` says what is missing and why it is not vendored) |
| Release APK signing | Blocked on owner | `kodra-release.yml` fails without `KODRA_KEYSTORE_BASE64`; no signed release has been produced |
| Discord presence (`icrawl.discord-vscode`) | Blocked on owner | Needs the Discord application ID and `discord_partner_sdk.aar`; the behaviour-equivalent implementation and its contract are in `docs/DISCORD.md` |
| Touch, immersive mode, IME, phone layout | Scaffolded, unverified | Code exists (`ExtraKeysView`, `InsetsBridge`, `docs/TOUCH.md`); every claim needs a physical device |
| Background survival (foreground service, wake lock) | Scaffolded, unverified | `KodraService` starts with `FOREGROUND_SERVICE_TYPE_DATA_SYNC` and a channel it creates itself; OEM process killing cannot be promised, see `docs/BATTERY.md` |

**Kodra is not usable yet.** The debug APK builds, carries the payload and starts on a tablet:
the workbench is the part that still does not come up, because the REH server exits before it
binds inside the Android userland. Installing today shows the app's own error screen with the
reason, not a blank window and not a crash.

## Documentation

| Document | Contents |
| --- | --- |
| [`PORTING_NOTES.md`](PORTING_NOTES.md) | Staged plan, architecture decisions, Electron-to-Android surface map, CI history, honest per-stage status |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | How the Activity, service, server, bootstrap and bridges fit together |
| [`docs/EXTENSIONS.md`](docs/EXTENSIONS.md) | Which extensions are bundled, at which tag, under which license |
| [`docs/BATTERY.md`](docs/BATTERY.md) | Battery-optimisation and phantom-process instructions for users |
| [`docs/DISCORD.md`](docs/DISCORD.md) | Discord presence: what is built, and the two files the owner has to supply |
| [`docs/TOUCH.md`](docs/TOUCH.md) | Every touch and layout deviation from the desktop, with the reason |
| [`kodra/BOOTSTRAP.md`](kodra/BOOTSTRAP.md) | Bootstrap package set, bionic Node build and the `$PREFIX` layout |
| [`kodra/TOOLCHAIN.md`](kodra/TOOLCHAIN.md) | NDK toolchain and native-addon rebuild matrix |
| [`kodra/RELEASE.md`](kodra/RELEASE.md) | Release process, signing secrets and the device verification checklist |
| [`kodra/android/README.md`](kodra/android/README.md) | Building the app locally, `chrome://inspect` setup |

## Repository layout

Upstream Code - OSS sources are kept as close to untouched as the port allows; Kodra's own
code lives in `kodra/` and its build glue in `build/kodra/`.

```
kodra/android/        Kotlin app (single Activity + foreground service + bridges)
kodra/deps/           Triage of every native dependency: rebuild / replace / omit / keep
build/kodra/          Inventory tooling and the packaged-server smoke test
docs/                 Architecture, extensions, battery and settings reference
```

## Installing

Sideload only — Kodra is not on the Play Store.

1. Download `kodra-debug-apk` from the newest green *Kodra Android Debug APK* run (or
   `kodra-release-apk` from a tagged GitHub Release).
2. `adb install -r kodra-debug-apk.apk`, or copy the APK to the device and open it with
   "install unknown apps" allowed for the file manager.
3. Launch Kodra and grant the two permissions it asks for: notifications (the server runs
   as a foreground service) and all-files access (the default project folder is
   `/storage/emulated/0/Kodra`).
4. **First launch installs ~260 MB** of verified payload into the app's private storage
   and shows a progress screen. It is done once per APK version.

### Android 12+ and the phantom process killer

Android 12 (API 31) and later kill child processes of an app once too many are running
("phantom processes"), which shows up as terminals dying, `git` being killed mid-clone, or
the server vanishing during a build. Allow more of them, per device:

```sh
adb shell "settings put global settings_enable_monitor_phantom_procs false"
# or, without disabling the monitor, raise both limits:
adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent"
adb shell "/system/bin/device_config put activity_manager max_phantom_processes 2147483647"
adb shell "settings put global settings_enable_monitor_phantom_procs true"
```

The setting survives reboots but not a factory reset. If `adb` is not available, the
same effect needs the app to be exempted from battery optimisation (Kodra asks for the
notification permission but not for a battery-optimisation exemption; grant it manually
in Settings → Apps → Kodra → Battery → Unrestricted for long builds).

## Building

The app builds with Gradle 8.9, AGP 8.7.3, Kotlin 1.9.24, `compileSdk 35`, `minSdk 21`,
`targetSdk 28`:

```sh
cd kodra/android
cp local.properties.example local.properties   # sdk.dir; never commit this file
gradle :app:assembleDebug
```

CI runs the same build in [`.github/workflows/kodra-android.yml`](.github/workflows/kodra-android.yml),
stages the payload from the newest `kodra-bootstrap-aarch64` and `vscode-reh-web-linux-arm64`
artifacts (`build/kodra/stage-apk-payload.sh`), runs the bundle unit tests, and uploads the
APK after checking the archives are inside it at the recorded size. A local
`gradle :app:assembleDebug` produces an APK **without** the payload — that is deliberate,
so the Kotlin can be built without 260 MB of artifacts; the app then shows the
"bootstrap missing" error instead of crashing. Secrets — keystore, OAuth client ID, Discord SDK — are
supplied through `local.properties`, environment variables or repository secrets and are
never committed.

## Licensing

Kodra keeps the upstream MIT license and `ThirdPartyNotices.txt`. Additional obligations
are recorded per component in [`docs/EXTENSIONS.md`](docs/EXTENSIONS.md) and
`PORTING_NOTES.md`; in particular the bundled `git` binary is GPL-2.0 and the bootstrap
packages carry their own licenses, which is why Kodra's own source stays public.
