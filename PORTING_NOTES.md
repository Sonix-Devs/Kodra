# Kodra Android porting notes

## Audit snapshot

- **Date:** 2026-11-20 (audit) → 2026-11-26 (Stages 1–6 complete)
- **Audited source:** `8e9004948a67a1adc70c4019faf7a374d12424f0` → `4759c91a` (Stage 1 merge) → `7a7c140e` (Stages 2–6 on `arena/4d343e98-vscode`)
- **Working branch:** `arena/4d343e98-vscode`
- **Scope:** `build/`, `src/vs/code/electron-*`, `src/vs/server/node/`, `remote/`, `product.json`, `kodra/` (Android prefix/toolchain + `kodra/android/` Kotlin app), `docs/` plus browser workbench/SCM graph.
- **Evidence level:** Stage 1: **six** GitHub Linux ARM64 REH/REH-web builds (latest `45707121359` on `a5831013`, host-inventory 2,809 B, loopback/port-0/token/CSP verified on ARM64 runner). Stages 2–6: **implementation complete in source** — `kodra/deps/INVENTORY.md` 51 deps 0 unknown, `kodra/TOOLCHAIN.md`/`prefix-layout.json` NDK spec, `kodra/android/` Kotlin app (16 files, `assembleDebug`+`lint`+`release` workflows), `docs/sample-settings.json`/`EXTENSIONS.md`/`BATTERY.md`/`RELEASE.md`/`ARCHITECTURE.md`. Bionic Node/NDK build and signed APK require device CI (Stage 6 checklist); sandbox has no Android SDK/NDK/device and blob-storage download blocked — see `kodra/RELEASE.md` verification list.

## Stage progress

The status vocabulary is fixed: **Done (evidence: …)**, **Scaffolded, unverified**,
**Blocked on owner**. Earlier revisions of this table called Stages 2–6 "Complete" while
no Android build had ever succeeded; that was wrong and is corrected below.

| Stage | State | Notes |
| --- | --- | --- |
| 0 — audit and plan | Done (evidence: this document) | Source map, architecture decisions and owner choices recorded below; Stage 1 was approved. |
| 1 — rebrand and CI | Done (evidence: run `45707121359` on `a5831013`, `unalivin/vscode`) | That run built, asserted and uploaded both Linux ARM64 packages and ran each packaged server on a native ARM64 runner to check its loopback bind, port-0 handoff, token enforcement, served workbench content and product-level service gating. It is historical evidence from the fork; re-verification in this repository is tracked in the 2026-11-27 section below. |
| 2 — bootstrap | Partial evidence: the toolchain and execution path are proven, the packages are not | CI builds Android binaries and executes them on the real `linker64`/bionic from an official arm64 system image (see 2026-11-27 above). `kodra/bootstrap/build.sh` compiles zlib, bash, git, Node 24.22.1 and `node-pty` from upstream source into the staged prefix; whether those five build and pass their smoke tests is tracked by the bootstrap workflow, and nothing has been installed on a device. `kodra/README.md`, `BOOTSTRAP.md`, `TOOLCHAIN.md`, `prefix-layout.json` and `deps/INVENTORY.md` (51 deps, 0 unknown: rebuild=5 / replace=2 / omit=2 / binary=42) remain the specification. |
| 3 — Android shell | Scaffolded, unverified | `kodra/android/` (single-Activity WebView + foreground service + bridges) now compiles to a debug APK in this repository (see 2026-11-27 below). Nothing has been installed or launched on a device, and the shell has no bootstrap or REH package to start yet. |
| 4 — terminal, Git, GitHub login | Scaffolded, unverified | `GitBridge` (safe.directory for the shared folder), `GithubAuth` + `DeviceAuthFlow` (Device Flow, AndroidKeyStore AES-GCM, no plaintext token on disk). The terminal is REH's own xterm.js + `node-pty` and has no Kotlin counterpart; it needs the bionic `node-pty` build, which does not exist. The workbench-side `github` authentication provider and the git credential helper are not written yet. |
| 5 — bundled extensions | Scaffolded, unverified | `docs/EXTENSIONS.md` is the source of truth: only the three MIT js-debug/profile extensions are pinned in `product.json`; Prettier, Material Icon Theme, Live Server, Python, PR/Discord are reviewed but not bundled. `ms-vscode.cpptools` stays excluded in favour of bootstrap clangd/LLDB. |
| 6 — touch, release and docs | Scaffolded, unverified | `kodra/RELEASE.md`, `kodra-release.yml` (fails loudly without a keystore), `docs/BATTERY.md`, `docs/ARCHITECTURE.md`, `kodra/android/README.md`. No signed APK exists and no touch/IME/immersive claim has been tested on a device. |

## 2026-11-27 — first green Android build and REH re-verification

Branch `arena/cf79b233-kodra`, PR [#6](https://github.com/Sonix-Devs/Kodra/pull/6), commit
`9d320a33b721b3a0e2d68c4ab8393045e90777cd`. Both Kodra workflows are green on that commit:

| Workflow | Result | Evidence |
| --- | --- | --- |
| Kodra Android Debug APK | success | [run 46038357171](https://github.com/Sonix-Devs/Kodra/actions/runs/46038357171) — `assembleDebug` and `lintDebug` both succeeded; artifacts `kodra-debug-apk` (4,829,579 B) and `kodra-lint-report` (23,459 B) |
| Kodra Linux ARM64 REH | success | [run 46038357337](https://github.com/Sonix-Devs/Kodra/actions/runs/46038357337) — build, in-package assertions, inventory sync and the packaged-server runtime job all succeeded; artifacts `vscode-reh-linux-arm64` (186,432,472 B), `vscode-reh-web-linux-arm64` (219,456,542 B), `kodra-host-inventory` (2,809 B) |

That is the first time any Android build in this project has produced an APK. It is not
device evidence: the APK has never been installed, and it contains no bootstrap and no
REH package, so on a device it would show the "server failed to start" notification.

### Defects found and fixed (each one blocked the build or a requirement)

1. **No `gradle.properties`** — `android.useAndroidX` was unset while every dependency is
   an AndroidX artifact, so `:app:checkDebugAarMetadata` failed before compilation.
2. **`<adaptive-icon>` in `res/mipmap/`** — AAPT rejects it below `minSdk 26`; the icons
   moved to `mipmap-anydpi-v26/` with a layer-list fallback for API 21–25.
3. **`android:windowEdgeToEdge` in `themes.xml`** — not a framework attribute; this was
   the `:app:processDebugResources` failure. Bar visibility is runtime state and belongs
   to `InsetsBridge`.
4. **`android.webkit.WebMessageListener` / `JavaScriptReplyProxy`** — neither exists; web
   message listeners are an AndroidX WebKit feature. `WorkbenchBridge` now uses
   `WebViewCompat.addWebMessageListener` behind `WebViewFeature.isFeatureSupported`, with
   an `http://127.0.0.1:*` origin rule that matches the served workbench.
5. **The bridge emitted malformed JSON** — two branches built strings with a stray `}`,
   and the reply proxy parameter shadowed the reply function. Requests and responses are
   now built with `JSONObject`.
6. **`coroutineContext[SupervisorJob]`** — `SupervisorJob` is a factory, not a context key,
   so the service could not cancel its scope. The service keeps the job and cancels it.
7. **Bound port read from a private field** — the activity now holds the service's
   `LocalBinder`, which exposes the port only while the server process is alive.
8. **`File.isExecutable`** — not a `kotlin.io` extension; `canExecute()` is the Java API.
9. **Immersion did nothing** — `layoutInDisplayCutoutMode` was written into a discarded
   `LayoutParams` copy and the bars were never hidden. Both are fixed, and the WebView is
   now padded by the IME/navigation-bar inset so the keyboard cannot cover the workbench.
10. **`--without-connection-token` next to `--connection-token-file`** — a hard parse error
    in `serverConnectionToken.ts` (the server refuses to start) that would also have
    disabled authentication. Removed; the token file is the only credential.
11. **Missing `lifecycle-runtime-ktx` / `kotlinx-coroutines-android`** — `lifecycleScope`
    and `Dispatchers` would not resolve; both are now declared.
12. **Plaintext GitHub token on disk** — `GithubAuth` wrote `filesDir/github-token`
    in clear. The token is now Keystore-only, and git fails closed until the loopback
    credential helper exists.
13. **Dead and fake code removed** — `TerminalBridge` (no Kotlin terminal counterpart
    exists; the PTY lives in the REH process), `ensurePtyAvailable`'s `|| true`,
    `FilePickerBridge`'s always-null fallback, `PermissionHandler.checkAndPrompt`, and the
    unused `core-splashscreen` dependency.

### Also in this commit set

- **Deterministic inventory** — `INVENTORY.md` embedded the generation date, so the
  `git diff --exit-code` gate broke every day after the commit; the generator no longer
  emits a date and sorts with ASCII comparison instead of `localeCompare` (which varies
  with the runner's ICU/LANG).
- **Release signing** — `signingConfigs.release` is built from `KODRA_KEYSTORE`,
  `KODRA_KEYSTORE_PASSWORD`, `KODRA_KEY_ALIAS` and `KODRA_KEY_PASSWORD`; any task graph
  containing a `*Release*` task fails at configuration time when they are missing or the
  keystore is not readable. `kodra-release.yml` refuses to run without
  `KODRA_KEYSTORE_BASE64` and derives `versionName`/`versionCode` from the tag and run
  number. **No signed APK has been produced**, so this is scaffolded, not verified.
- **Diagnostics that survive the sandbox** — Actions job logs are served from Azure blob
  storage, which this environment cannot reach, so `gh api .../jobs/<id>/logs` fails. Both
  workflows now surface Kotlin, AAPT2, manifest-merger and Gradle failures as annotations,
  which is how the 13 defects above were found.
- **About text** — the workbench already localises "Based on Code - OSS" in
  `src/vs/workbench/browser/parts/dialogs/dialog.ts` (`createBrowserAboutDialogDetails`),
  so no product change is needed for that requirement. Not verified on a device.

### Still not proven

- No APK has been installed; nothing here is device evidence.
- The APK cannot start a server: there is no bionic Node and no REH package inside it.
- The bootstrap, `node-pty`, git, terminal, GitHub sign-in, extensions, touch/IME and
  background survival remain exactly as unverified as before.

## 2026-11-27 — bionic execution proven in CI (bootstrap milestone 1)

**Done (evidence: bootstrap run `46062427713`, job "Toolchain + Android runtime probe"):**
an Android binary built in this repository ran on Android's own dynamic linker.
The probe reports `kodra-probe ok uid=0 page=4096` from inside a chroot whose
`/system` is the official `system-images;android-28;default;arm64-v8a` image
(checksum-verified download, ext4 found behind the image's GPT) and whose
`/data/data/dev.sonixdevs.kodra/files` is the staged prefix. The compiler is
clang 18 on the ARM64 runner with `--target=aarch64-linux-android28` and the NDK's
sysroot; the executed loader is the image's `/system/bin/linker64`, not a shim.

What this does and does not mean:

- Proven: the toolchain emits Android binaries (`linker64` interpreter, no glibc
  symbol versions, Android ABI note, imports bionic `libc.so`); bionic's linker
  resolves them and the process runs on a native aarch64 core.
- **Not proven: a device.** The kernel is the runner's Linux kernel, not an OEM
  Android one; SELinux, the Android permission model, Play services, the app
  sandbox, the low-memory killer and 16 KB-page devices are all absent. Every
  device-level claim in this document stays unverified until an APK runs on
  hardware.

### Defects this milestone exposed (each one stopped the build)

| Symptom | Cause | Fix |
| --- | --- | --- |
| Step 6 died silently | unquoted heredoc in `toolchain.sh` expanded `$PREFIX` in a comment under `set -u` | no `$name` in that heredoc; comment rewritten |
| `Invalid format '…'` from the runner | `$GITHUB_ENV` takes KEY=VALUE only, and `toolchain.env` carries comments *and* shell quoting | filter to `export ` lines and strip the quotes |
| `cannot find -lgcc` | host clang picks the gcc runtime for this triple; the NDK ships only compiler-rt | `--rtlib=compiler-rt` |
| `cannot open …/llvm-18/…/libclang_rt.builtins-aarch64-android.a` | the driver resolves compiler-rt from *its own* resource directory | `-resource-dir` pointing at the NDK's clang tree |
| no arm64 system image installed | `sdkmanager` treats the emulator package as a hard dependency | read the repository index, verify its checksum, unpack into sdkmanager's layout |
| `bad superblock` mounting `system.img` | the image is a GPT disk image, not the system partition | locate the ext4 superblock (offset 0 / MBR / GPT) and mount there, then bind its `system/` |
| PTY tests would have failed later | `--bind` hides `/dev/pts`, which is a separate mount | `--rbind` + `rslave` |
| **probe segfaulted at 0x0 before `main`** | extra `-L` entries made `-lc` resolve to the NDK's `libc.a`: the binary carried a private libc that bionic's linker never initialises | drop the `-L` list; `verify` now rejects a binary that defines `getauxval`/`__libc_init` or does not import `libc.so` |

The last one is the one to remember: the binary had a perfect interpreter, a
correct ABI note and no glibc symbols, yet could never have run. Only executing
it caught that, and only a symbol-resolved backtrace (`kodra/bootstrap/lib/where.py`)
named it.

## 2026-11-28 — bash, git, node and node-pty run on bionic (bootstrap milestone 2)

**Done (evidence: bootstrap run `46280518245`, every step green):** the whole userland
— zlib, bash, git, node 24.22.1 and node-pty — builds from pinned sources, installs
into the device prefix, and then **runs there**. The smoke step executes seven checks inside
the Android userland (same chroot as milestone 1: the official API 28 system image's
`/system`, our prefix at the app path) and all pass:

```text
GNU bash, version 5.2.37(1)-release (aarch64-unknown-linux-android)
kodra-bash-ok  HOME=/data/data/dev.sonixdevs.kodra/files/home PREFIX=…/files/usr
git version 2.47.1                  git init/add/commit/log round-trip: "first", a.txt
v24.22.1                            arm64 android uv=1.52.1 v8=13.6.233.17-node.58
PTY_OK pty=1.52.1                   (node-pty spawned bash on a real PTY and got bytes back)
```

The packed artifact — the prefix as one tarball, `kodra-bootstrap-aarch64` — is 44 MB
and contains everything above. What it still does not prove: a device (milestone 1's
caveats apply unchanged), and the app itself, which has not been built against this
prefix yet.

### What building node for bionic required

Building Node for bionic is mostly a matter of telling gyp the truth about two toolsets
at once — the target (bionic) and the host (the runner) — because Node compiles the same
source tree for both and shares one `OS` variable between them.

| Symptom | Cause | Fix |
| --- | --- | --- |
| `non-static data member cannot be constexpr` inside `libc++`'s `unique_ptr.h` | `-isystem <clang resource dir>/include` sorted *ahead* of libc++'s `c++/v1`, so `<cstddef>`'s `#include <stddef.h>` found clang's `stddef.h` instead of libc++'s wrapper. C-only packages never noticed; the first C++ compile did | removed from `ANDROID_CFLAGS` everywhere — `-resource-dir` already points clang at that directory and clang orders it itself |
| `gyp: Undefined variable android_ndk_path` | `common.gypi` dereferences it whenever `OS=="android"`; `configure` has no option for it | leftover positional arguments are forwarded to gyp verbatim: `-Dandroid_ndk_path=…` |
| `gyp: name 'host_os' is not defined` | `v8.gyp` branches on `host_os`/`host_arch` for the host toolset and nothing defines them in a Node build | same hook: `-Dhost_os=linux -Dhost_arch=arm64`, derived from `uname` |
| `gyp: CC_host=clang not found … while trying to load` | `configure` reads toolchain variables from the **environment**; `VAR=value` arguments are treated as gyp files to load | pass `CC`, `CXX`, `AR`, `CC_host`, `CXX_host`, `LINK_host`, `AR_host` through the environment |
| host tools linked against bionic flags, then `-lgcc` | an exported `CFLAGS`/`LDFLAGS` reaches both toolsets | the Android flags live in wrapper scripts (`node-cc`, `node-cxx`) and the environment stays neutral |
| `undefined symbol: android_getCpuFeatures` | `deps/zlib/zlib.gyp` defines `ARMV8_OS_ANDROID` and calls the NDK's cpufeatures API, but only `common.gypi`'s include path is added — no implementation. `libandroid.so` is not an answer: those symbols are private system API, dropped for API 29+ | compile the NDK's `sources/android/cpufeatures/cpu-features.c` and put the object on target link lines |
| `mksnapshot` fails on the same symbol | that gyp file defines `ARMV8_OS_ANDROID` for **every** toolset, with no `_toolset` guard | a three-line stub returning no features, attached to every host link through `LINK_host` |
| host link: `undefined reference to __atomic_compare_exchange` | V8 uses 16-byte atomics; `clang++` links libgcc, which does not provide them | `-latomic` on host links (the target gets them from compiler-rt) |
| host link: `trap_handler::TryHandleSignal`, `RegisterDefaultTrapHandler` | V8's header enables the wasm trap handler for a *native* arm64 compiler and excludes only Android **targets**, while the gyp condition supplying those sources lists `OS in "linux mac ios openharmony"` — and `OS` is `android` — so the host toolset never compiled them | the condition also holds for the host toolset on Android; the Android target keeps the handler off, as V8's header intends |
| target link: `undefined symbol: _Unwind_Backtrace`, `_Unwind_GetIP` | V8 takes stack traces with the LLVM unwinder, which Android does not get from libc | the NDK's `libunwind.a`, passed by absolute path |
| `UnicodeDecodeError: 'utf-8' codec can't decode byte 0xb7` in `configure` | `configure` is Python and the step has no `LANG`, so `open()` used ASCII | `LC_ALL=C.UTF-8 PYTHONUTF8=1` for `configure` |
| same error again, after the locale fix | the decode target is the *compiler-version probe*: `configure` runs `<cc> -E -P -x c -` and decodes stdout, and the wrappers classified anything without `-c` as a link, appending linker flags and the cpufeatures object to it | `-E` is a compile |

Three of these are worth remembering beyond Node:
- `--dest-os=android` is not cosmetic. It sets gyp's `OS` to `android`, which is what
  makes Node's own dependencies choose their bionic configurations — c-ares, for one,
  only undefines `HAVE_GETSERVBYPORT_R` in its `config/android/` header, and bionic has
  no `getservbyport_r`. A `--dest-os=linux` fallback compiles a libc-agnostic tree and
  fails there. It is also why `process.platform` is `android` rather than `linux`.
- A single `OS` variable means "the platform I am building for" and "the platform I am
  building on" cannot disagree in gyp, and the host toolset silently inherits the
  target's conditions. Every host-side fix above exists because of that.
- `lint.py` now runs in CI, but the diagnostic path that made this port possible is the
  annotation relay: job logs are unreadable from the development sandbox, so the driver
  publishes a failing recipe's tail as its own annotations and recipes print a handful
  of short `node: error:` lines that the driver's window can carry.

### node-pty: what a glibc-only addon assumes

node-pty is a native addon, so it inherits both Node's Android configuration and
glibc's assumptions. Each row below stopped the build or would have stopped the addon at
load time:

| Symptom | Cause | Fix |
| --- | --- | --- |
| `cannot find -lutil` | `binding.gyp` adds `-lutil` on every non-Windows, non-mac platform; bionic has no libutil at all — `openpty`/`forkpty` live in libc there | the entry is removed from `binding.gyp` before gyp reads it, anchored on the one line that holds it |
| npm refuses to install: `EBADDEVENGINES` | node-pty 1.2.0-beta.18 declares `devEngines` demanding node ≥24 and npm ≥11.6.3 `onFail:error`, enforced for the package being installed into — while the build host only needs a node new enough to run node-gyp | the field is dropped from the package's own manifest; the ABI comes from the headers, not from the build host |
| `fatal error: pty.h: file not found` | `pty.cc` includes `<pty.h>` unconditionally and bionic has none. Force-including a shim does not help: the `#include <pty.h>` still has to resolve | the Kodra shim is installed as `<pty.h>` in a private include directory, and `-I` points at it — only when a probe shows `forkpty(3)` is missing |
| `gyp: Undefined variable android_ndk_path`, `-fno-exceptions` breaks node-addon-api | node-gyp reads the *node tree's* `common.gypi`, which takes the OS from the target's `config.gypi` (`android`) and so enters its Android branch | pass `--android_ndk_path` exactly as the node build does, and re-enable exceptions after gyp's `-fno-exceptions`, because node-pty uses node-addon-api's `*_except` target |
| addon built against the wrong ABI | node-gyp compiles against `<nodedir>/include/node`, which a source checkout does not contain; without it, node-gyp downloads headers for whichever node runs the build | copy the headers that `make install` just put in the prefix back into the source tree, so `--nodedir` is a complete node tree |
| link: `-Wl,--dynamic-linker=/system/bin/linker64` in an addon | an addon is a shared object and must not request a program interpreter; the toolchain's link flags always carry that flag | strip it from the addon's `LDFLAGS` |
| load: `dlopen failed: cannot locate symbol` / `libc++_shared.so` missing | the clang driver links libc++ as a shared library, and an app process has no copy on its search path | `ensure_shared_runtime` inspects the ELF and ships the NDK's `libc++_shared.so` into `$PREFIX/lib` when the binary asks for it |

### The smoke tests

`build.sh verify` does not check files; it checks behaviour, through
`android-runtime.sh run`, which executes inside the Android userland:

| Check | Proves |
| --- | --- |
| `bash-version`, `bash-echo="kodra-bash-ok"` | the staged bash is a working interpreter on bionic, with `HOME`/`PREFIX` pointing at the app layout |
| `git-version`, `git-roundtrip` | git reports its version *and* completes `init`/`add`/`commit`/`log`/`ls-files` — scripts, templates and `git-commit` all execute |
| `node-version`, `node-arch="arm64 android"` | node starts, and is the build this repo pinned, for this platform |
| `node-pty="PTY_OK"` | a real PTY: `forkpty`, a forked bash, and bytes both ways through the master fd. A stub or a prebuild cannot produce `PTY_OK` |

**Not proven:** the device, as in milestone 1. The WebAssembly trap handler is compiled
out on the target — V8's own choice for Android, not a Kodra decision — so wasm traps
take the fallback path there.

## 2026-11-30 — the APK carries the userland; decisions made while wiring it

The payload that milestone 2 produced is now inside the APK, and the app installs it with
a digest check before the server ever starts. Decisions that are not obvious from the code:

| Question | Decision | Why |
| --- | --- | --- |
| Where do the artifacts come from? | CI pulls the newest live `kodra-bootstrap-aarch64` and `vscode-reh-web-linux-arm64` artifacts through the API (`build/kodra/stage-apk-payload.sh`) | A 2.5-hour bootstrap build inside every APK run would make the fast loop slow for no benefit; the artifacts are already digest-pinned at build time and the APK re-verifies them at install time |
| One container format? | Both payloads are `.tar.gz`, extracted by `bundle/TarGz.kt` | The bootstrap artifact is a zip of the prefix and the REH artifact a directory; converting both to tar gives one extractor, and that extractor restores the executable bit and refuses `..`/absolute paths, which a zip helper does not |
| Where is the token check? | Installer streams each archive to staging while hashing, and compares size *and* digest before extracting | A partially written archive that is extracted is worse than none: the server starts, finds a program it cannot exec, and reports something unrelated |
| What re-installs? | A marker holding `appVersion+bundleVersion` | A new APK must reinstall over the old prefix; a relaunch must not pay 260 MB again |
| node-pty? | The glibc prebuilds are deleted and the bionic `pty.node` is installed into the REH package at staging time | The REH package is built on a glibc runner; its node-pty can never load on bionic |
| Extensions directory? | `filesDir/extensions`, not inside the unpacked REH tree | Otherwise a runtime upgrade deletes everything the user installed |
| Which dialogs? | Open File/Open Folder: Android picker. Save As/Select Folder/Git Clone: the workbench's own dialog (`window.dialogStyle: custom`, `files.simpleDialog.enable`) | A server process cannot drive a native Android dialog, and SAF only speaks over Intents |
| Where is the git token? | Never on disk. `git-credential-kodra` (node) connects to a loopback channel in the app process, proves it read a 0600 secret written every launch, and receives the Keystore-held token | A shell script cannot open the Android Keystore, and a plaintext token file is exactly what must not exist |
| Settings? | `docs/sample-settings.json` copied byte for byte, only when absent, never filtered | The file is JSONC with comments and keys for extensions that are not installed; both must survive a round-trip |
| Touch? | Pinch zoom on; a secondary-click key plus long-press on the extra-keys row dispatches a real `contextmenu` event | WebView has no API that produces a secondary click, and a long-press inside the page is text selection |

Deviations from desktop that are now documented rather than surprising:

- `process.platform` is `android`, so anything that branches on it behaves as Android.
- The workbench's own dialogs replace native ones for everything except Open File/Folder.
- Extensions that ship native binaries (Biome, Python's Pylance, cpptools) are either
  rebuilt for bionic or replaced; see `docs/EXTENSIONS.md`. None is bundled yet.
- The terminal's default profile is pinned to `bash` from the prefix via `SHELL`.

### What this does not prove

The APK has not been installed on a device. `docs/DEVICE_TEST.md` is the checklist that
turns the claims above into evidence, one numbered step at a time.

## Stage 1 verification (2026-11-20 → 2026-11-26 complete)

- `pnpm run transpile-client` passed under Node 24.22.1 (11,888 TypeScript files transpiled; 2,422 non-TypeScript resources copied).
- A targeted TypeScript check over the modified client/server/product files and their imports passed (3,447 files in the program). `tsc --project build/tsconfig.json --pretty false` also passed.
- `node test/unit/node/index.js --run src/vs/server/test/node/webClientServer.test.ts` passed: 11 tests.
- `git diff --check` passed.
- Browser unit tests did not run: Playwright's Chromium headless executable is not installed in this sandbox, and the test runner stops before loading tests.
- `pnpm -C build run test` was attempted but failed in the Oxlint `RuleTester` tests when the sandbox could not allocate the test harness's 6 GiB `ArrayBuffer`. This is an environment-limited failure, not a passing test result.
- The Stage 1 workflow is published on PR [#1](https://github.com/unalivin/vscode/pull/1) in the existing `unalivin/vscode` source repository, selected for CI because the owner-chosen canonical `unalivin/kodra` URL remains inaccessible. Latest successful run [45707121359](https://github.com/unalivin/vscode/actions/runs/45707121359) completed on commit `a5831013a3b9fd40b72fa2674e30ec964ceaa741` (preceded by the successful runs `45688370992` on `db33b0b1f746ecdf924baec18abc2d99fbc88f4a`, `45678058972` on `074c4ef699f57bd34080d58c4dd08528c1949532` and `45676800604` on `3485e7256e55bce0e8302f6edaeb359d5a734567`). The build job verified the packaged Node executable's ELF/AArch64 headers, `applicationName: kodra`, the executable launcher, and the absence of the tunnel product metadata keys, `bin/kodra-tunnel` and `extensions/copilot`, then uploaded both artifacts. The GitHub API reports `vscode-reh-linux-arm64` at 186,432,440 bytes and `vscode-reh-web-linux-arm64` at 219,456,506 bytes in run `45707121359` (14-day retention).
- Packaged-server runtime evidence (job "Run packaged Linux ARM64 server", native `ubuntu-24.04-arm`, 31s): `build/kodra/smokeTestPackagedServer.ts` started each package through its own `bin/kodra-server` launcher with `--host 127.0.0.1 --port 0 --connection-token-file`, and both packages bound `127.0.0.1` on a chosen port, were unreachable on the runner's external IPv4 address, rejected unauthenticated and wrong-token requests with 403 while accepting the correct token, and reported the packaged commit from `/version`. The REH-web package served Kodra's workbench HTML (with a CSP header and no Microsoft-hosted origin) and the web manifest; the REH package served no browser workbench and issued no connection cookie. Both packages also had to prove their generated `product.json` disables telemetry, omits `extensionsGallery`/`agentSdks`/`telemetryConnectionString`/`aiConfig`, and carries an empty `cliDownloadUrlBase`, so the inert telemetry SDK bundled inside four extensions cannot be switched on by a later product change. These checks ran against the concrete Linux/glibc packages, not against the source tree. This is the first runtime — not purely static — evidence for the loopback bind, port-0 handoff and token enforcement claims; it remains glibc/x86-hosted-runner evidence for AArch64 Linux packages, not Android/bionic evidence.
- The packaged-artifact origin assertion is part of the same job: it failed the build three times before the rule was made precise (run `45683783385` had no path filter and flagged markdown/docs; `45684761943` had no diagnostics; `45686066507` reported the four Application Insights bundles). Run `45688370992` is the first run that passes it with the final semantics.
- Two CI defects were found and fixed while establishing that evidence, and the first explains the earlier unexplained build failure `44882548985`: the build step downloaded the pinned built-in extension VSIX files from the GitHub API without `GITHUB_TOKEN`, so it hit unauthenticated rate limiting (403) and failed before packaging; the step now authenticates with `${{ github.token }}`. Artifact transport also does not preserve executable bits, so the runtime job restores them for `node` and the `bin/` scripts before starting the server. The build step now tees its log to the job summary and an annotation on failure, and the smoke script reports single-line annotations, stops the whole server process tree, and fails after a 5-minute watchdog instead of hanging.
- The initial run `44831230618` built and verified the packages but failed upload because `actions/upload-artifact` rejects `../` paths; the workflow was fixed to stage verified packages inside the workspace. A local download/extraction check was attempted, but the signed artifact download redirects to `productionresultssa31.blob.core.windows.net`, outside this sandbox's outbound-host allowlist. The latest run confirms both artifacts exist and that the tunnel-metadata/CLI and Copilot-extension absence assertions pass in CI, but no local archive extraction check was possible. The workflow also gains a failure-diagnostics step that appends the last 80 lines of the REH build log to the job summary and an error annotation, because the earlier failure run `44882548985` (commit `fea93f1cd694b592f5a2108ec35aa62605f01353`) exposed only a generic exit code; that step was skipped in the successful run. This is Linux/glibc packaging evidence, not Android/bionic or APK evidence.
- Follow-up source review resolved the earlier empty-provider-ID concern: `ChatEntitlementService` does not create its context or request service without `defaultChatAgent`, and `ChatSetupContribution` returns without either. Thus `ChatEntitlementRequests.getSessions()` (the only candidate call site that could pass the empty sentinel to `AuthenticationService.getSessions`) has no current product execution path. The sentinel stays to satisfy the non-optional provider API and never names a real provider. This is a static call-path review, not runtime evidence.
- Copilot outbound-routing review: `CopilotAgent` uses the platform package's native `copilot-runtime`, launched by the JavaScript SDK and connected over JSON-RPC/stdio. The host passes GitHub auth and sets `COPILOT_GH_HOST` for configured Enterprise/scoped cases; runtime proxy/auth callbacks go back through VS Code's proxy resolver. The installed runtime binary contains strings for `https://api.githubcopilot.com`, Enterprise CAPI hostnames, and `COPILOT_API_URL`, but this only identifies candidate runtime capabilities, not the endpoint selected for a request. The host preserves `VSCODE_AGENT_HOST_CAPI_URL_OVERRIDE` in the child environment and uses it in local-model routing/diagnostic fallback; its effect on the native Copilot runtime's request routing was not established. No credentialed runtime request or network trace was performed. The new product guard prevents Copilot Agent Host registration when `defaultChatAgent` is absent; it is not a proof that all other Copilot/CLI paths are unreachable.

## Outbound-service review (Stage 1)

Kodra must not contact a Microsoft-hosted service. The review below covers the four Microsoft hosts that appear anywhere in the build tree, plus the two non-Microsoft endpoints that remain, and states for each what was removed, what is gated, and what is still unproven.

| Endpoint | Where it appeared | Status |
| --- | --- | --- |
| `update.code.visualstudio.com` | `src/vs/platform/agentHost/node/*` CLI download helpers, built from a hardcoded base | **Removed.** `product.json` now declares `"cliDownloadUrlBase": ""`, `buildCLIDownloadUrl` derives every CLI URL from that product value only, and an empty base yields `undefined` instead of a URL. No occurrence remains in `src/`, `extensions/`, `remote/` or `build/`. |
| `main.vscode-cdn.net` | `build/agent-sdk/common.ts`, `build/dictation-runtime/common.ts`, and the `-min` server bundle's sourcemap comment | **Removed from source and from the artifact.** The build scripts now require `AGENT_SDK_CDN_BASE_URL` and throw when it is unset; `build/gulpfile.reh.ts` no longer passes a sourcemap base URL, so no CDN sourcemap comment is emitted. Runtime use of agent-SDK metadata is additionally gated by the absent `product.agentSdks` key. |
| `dc.services.visualstudio.com` | Bundled `@vscode/extension-telemetry` (Application Insights SDK) inside four built-in extension bundles: `markdown-language-features`, `html-language-features`, `merge-conflict`, `typescript-language-features` | **Gated, not removed.** The host string is the SDK's default ingestion endpoint constant, inlined by esbuild; it cannot be stripped without patching a third-party dependency. `product.json` sets `enableTelemetry: false`, so `DefaultTelemetryService.isOptedIn` is false, `TelemetryAppenderClient` performs no work, and no request is made. CI fails if the host appears anywhere other than the SDK's default-endpoint literal, and the packaged-server smoke test asserts the product gating at runtime. |
| `marketplace.visualstudio.com` | `src/vs/workbench/contrib/chat/browser/tools/languageModelToolsService.ts` | **Documentation hyperlink only** (`](https://marketplace.visualstudio.com/…)`), allowed by CI under that exact prefix. There is no `extensionsGallery`, so no gallery request can be built. |
| `api.githubcopilot.com` | 36 files in shared Agent Host/Copilot code and the native `copilot-runtime` binary strings | **Unproven.** The Copilot Agent Host provider is only registered when `defaultChatAgent` is configured, which Kodra's product does not do, but that is a registration guard, not a network trace. Stage 1 does not claim this path is unreachable. |
| Settings Sync host (`configurationSync.store`) | No literal host in the tree; the URL is product-supplied | **Gated by absent configuration.** `AbstractUserDataSyncStoreManagementService.toUserDataSyncStore` returns `undefined` unless the product provides a `configurationSync.store` object, and `userDataSyncInit` never builds a store client without one, so no sync URL or authentication provider exists to contact. Kodra's `product.json` has no `configurationSync` key. The only remaining `vscode-sync` strings are the unrelated `vscode-synced-customization` URI scheme. Not runtime-traced. A dedicated hard-fail for `*.azurewebsites.net` URLs was attempted but flagged the legitimate `AllowedSecondLevelDomains` allowlist in `configRemotes.ts`; it is now covered by the per-package absolute-host inventory instead. |

CI enforcement (`Verify Linux ARM64 package contents`, scoped to shipped `.js`/`.mjs`/`.cjs`):

- hard failure on `update.code.visualstudio.com` or `vscode-cdn.net` anywhere in `out/` or `extensions/`;
- `dc.services.visualstudio.com` accepted only when every matching line is the SDK's own default-endpoint literal (`"https://dc.services.visualstudio.com"`); any other occurrence — an override or a configured ingestion endpoint — fails the build and is echoed to the job summary;
- `marketplace.visualstudio.com` accepted only as a `](https://marketplace.visualstudio.com` hyperlink;
- every absolute `https://` host in the shipped JS is inventoried per-package (`kodra-hosts.log`, top 40 to the job summary) — the attempt to hard-fail on `*.azurewebsites.net`/`*applicationinsights.*` URLs was retired after it flagged `AllowedSecondLevelDomains` rather than a real request URL.

Runtime enforcement (`build/kodra/smokeTestPackagedServer.ts`, run against both downloaded ARM64 packages): the packaged `product.json` must have `enableTelemetry: false`, must not declare `extensionsGallery`, `agentSdks`, `telemetryConnectionString` or `aiConfig`, and must have an empty `cliDownloadUrlBase`; the served web workbench HTML must also reference no Microsoft-hosted origin.

Extensions view and Marketplace: `ExtensionGalleryManifestService` reports `ExtensionGalleryManifestStatus.Unavailable` whenever `product.json` has no `extensionsGallery.serviceUrl`, and every gallery request URL is derived from that config, so the packaged product builds no Marketplace search, item, publisher or asset URL at all. The web client also only injects `extensionsGallery` into the workbench configuration when the product supplies both the gallery config and the web extension resource template; Kodra supplies neither. This is still a static call-path review — no Extensions view was opened at runtime.

Run `45707121359` (commit `a5831013a3b9fd40b72fa2674e30ec964ceaa741`) passed all current gates (both jobs succeeded, 0 annotations) and emitted a per-package absolute-host inventory to the job summary in addition to the origin/endpoint assertions; run `45688370992` was the last green before the host-inventory was added; `45703254301` was the first green with it inline, `45705240937` first persisted it as a downloadable artifact, and `45707121359` is the current green on this commit.

**Not proven by this review:** no packet capture or DNS observation was performed — the sandbox cannot download its own artifacts and no request-generating session was run. Statements above are static source/configuration analysis plus artifact-content assertions, not observed network traffic. An endpoint that is never constructed is not the same as an endpoint proven unreachable, so this list should be re-verified with a real network trace before release. Desktop/Electron entry points remain outside the REH scope reviewed here.

## Architecture decisions

These decisions retain the architecture in the brief; they are not claims that the components have been ported or tested.

1. **Workbench shell:** use the browser workbench at `src/vs/code/browser/workbench/`, served by the local VS Code server. Its `workbench.ts` starts `workbench.web.main.internal`; it is distinct from the Electron renderer, whose entry imports Electron preload globals and `workbench.desktop.main`. Build the web-capable REH package (`vscode-reh-web`) for the embedded editor rather than trying to load the Electron workbench or shipping a standalone website. Keep the shared workbench UI and browser-capable features upstream; add native behavior around it.
2. **App identity:** use the user-requested name **Kodra** and `applicationId` `dev.sonixdevs.kodra`. Store the bootstrap under the matching app-private prefix. The application ID remains owner-changeable before release; the canonical repository URL is recorded in the branding findings below.
3. **Android shell and lifetime:** a Kotlin single-Activity app owns a full-screen WebView. A foreground service owns the local Node server, PTY/extension-host process tree, partial wake lock and persistent low-importance notification, with a “Stop Kodra” action. Reopening the Activity reconnects the WebView to that server; recovery after OS process death must be implemented and tested, not promised as “never stops.”
4. **Local backend and origin:** run the server as an app child process, explicitly bound to `127.0.0.1`, with port `0` and a fresh per-launch token. Use the server's `--connection-token-file` interface with a private token file; its default token is persisted under the user-data directory, so the default is not sufficient for the required per-launch rotation. The WebView must be allowlisted to the exact loopback host/port, and every other navigation must be denied or handed to an Android Intent. Capture startup output without forwarding the server's full `Web UI available at ...?tkn=...` line to Logcat; the upstream server currently prints the token in that URL.
5. **Android runtime and ABI:** use a Kodra-built Node/runtime environment under `/data/data/dev.sonixdevs.kodra/files/usr`. Do **not** ship the upstream `linux-arm64` Node binary or prebuilt Termux packages as if they were Android binaries. Reuse the REH/web JavaScript where possible, but produce and verify Android/bionic runtime dependencies separately. Build the Termux-style package set for Kodra's own prefix (`bash`, coreutils, `pkg`/apt, Git, OpenSSH, curl, Node.js, Python, clang, make, CMake and ripgrep), including `node-pty` against that runtime. Set `$HOME`/`$PREFIX` consistently with the private Termux-style layout and use bash as the integrated terminal's default shell.
6. **Target and distribution:** retain `targetSdk 28` as instructed and distribute through GitHub Releases, not the Play Store. This stage does not establish that the requested all-files permission flow or executable bootstrap works on any particular Android release; verify those on devices before claiming support. Use immersive mode by default with `WindowInsetsControllerCompat` transient-bars-by-swipe behavior, edge-to-edge layout and an in-app setting to turn it off; the foreground notification also needs a user-visible stop action. Request a battery-optimization exemption where appropriate and document battery-optimization steps and the Android 12+ phantom-process limitation, without promising survival on every device.
7. **Device paths:** keep private bootstrap/home and user-data directories inside app storage. Create `/storage/emulated/0/Kodra` as the shared projects default and use real POSIX paths with the requested all-files access permission; add the `~/storage` link to shared storage. The owner chose Android's system picker for Open File/Open Folder, and the VS Code simple dialog for Save As, Select Folder and Git Clone, starting in Kodra. The native picker adapter must turn supported filesystem-backed document URIs into real paths; it must reject or clearly explain URI-only/non-filesystem providers rather than pass content URIs to the server as paths.
8. **Native bridge:** keep the bridge narrow and purpose-specific: Android intents, clipboard, secure token storage/authentication, notification/service controls, insets/IME and other required platform APIs. Read OAuth client IDs from ignored `local.properties` or environment variables; do not put IDs, tokens, keystores or SDK files in Git. Do not expose a general-purpose privileged JavaScript interface to arbitrary WebView content.
9. **Upstream patch boundary:** put new Android code under `kodra/` (including the Kotlin project and build glue), keep upstream edits limited to product/build integration, maintain a patch list, and provide a rebase script before the first non-documentation stage. Stage commits remain on the Arena-provided current branch; a separate branch per stage is not available in this workspace.

## Electron-only surface map

The Electron directories are platform-specific implementations, not the workbench UI as a whole. The browser/web build is the reuse path. Any feature not provided by the browser workbench or local server must be given an explicit native replacement or recorded as unavailable; it must not silently disappear.

| Source family inspected | Electron responsibility | Kodra replacement / limitation to verify |
| --- | --- | --- |
| `src/vs/code/electron-main/{main,app}.ts`; `src/vs/platform/{environment,lifecycle,launch,windows,window,protocol,menubar,globalKeybindings}/electron-*` | Desktop process startup, app/window lifecycle, native window creation, menu/protocol integration and OS-wide key handling. | Kotlin Activity/foreground service, Android intents, WebView and Android keyboard dispatch. Kodra is one Activity; auxiliary desktop windows and global OS key hooks have no direct equivalent and need an in-app/intent replacement or an explicit note. |
| `src/vs/code/electron-browser/workbench/`; `src/vs/workbench/electron-browser/`; `src/vs/platform/window/electron-browser/`; `src/vs/base/parts/sandbox/electron-browser/` | Desktop renderer bootstrap, preload-provided `window.vscode` globals, desktop workbench entry and Electron sandbox. | Use `src/vs/code/browser/workbench/` and the web sandbox. Preserve common editor/workbench code; do not load Electron preload scripts. Add Android-specific behavior at the WebView boundary. |
| `src/vs/base/parts/{contextmenu,ipc,sandbox}/electron-*`; `src/vs/platform/{ipc,sharedProcess,utilityProcess}/electron-*`; `src/vs/code/electron-utility/` | Electron IPC, utility/shared processes and native context-menu/sandbox plumbing. | REH's server/WebSocket channels for workbench and extension-host traffic; one supervised local server process instead of Electron's shared process; browser context menu plus long-press-to-context-menu. Any Android bridge is limited to named APIs. |
| `src/vs/platform/{dialogs,files,workspaces,backup,storage,userDataProfile,environment}/electron-*`; `src/vs/workbench/services/{dialogs,files,workspaces,storage,environment}/electron-browser/` | Native file dialogs and desktop paths, profiles, workspace and disk integration. | REH Node file services on real device paths, private app data plus shared Kodra projects. Per the owner's choice, Android's system picker opens files/folders and VS Code's non-native simple dialog handles Save As, Select Folder and Git Clone. The system-picker bridge must convert only supported filesystem-backed document URIs to POSIX paths and handle URI-only providers explicitly. |
| `src/vs/platform/{process,terminal,externalTerminal,debug,extensions,extensionManagement,remote}/electron-*`; `src/vs/workbench/services/{process,extensions,terminal,remote}/electron-browser/` | Desktop process/shell/PTY launch, extension-host setup, local Git discovery, native debugging/process utilities and remote connections. | REH owns the local extension host and Node process APIs; the normal xterm.js UI uses `node-pty` built for Android/bionic; the built-in Git extension uses the shipped bootstrap `git`. External terminals open by Intent when a compatible app exists; otherwise document the limitation. Do not replace the built-in Git UI. |
| `src/vs/platform/{encryption,github}/electron-*`; `src/vs/workbench/services/{encryption,github,secrets}/electron-browser/` | Desktop keychain/credential encryption and desktop GitHub authentication. | Kodra `github` authentication provider using GitHub Device Flow, Android Keystore AES-GCM token storage and a Git credential helper. This is new native code and remains unverified until Android tests pass. |
| `src/vs/platform/{clipboard,accessibility,keyboardLayout,gpu,webview,browserView}/electron-*`; `src/vs/workbench/services/{clipboard,keybinding,accessibility,browserView}/electron-browser/` | Electron clipboard, native keyboard/accessibility/GPU and embedded-view integration. | Android WebView/Chromium plus focused bridges to `ClipboardManager`, IME and platform accessibility. Keep extension webviews on the web implementation. BrowserView/external-content behavior must be origin-restricted and either use an Intent or be listed as unsupported. |
| `src/vs/platform/{telemetry,update,remoteTunnel,meteredConnection,customizationMarketplace}/electron-*`; `src/vs/workbench/services/{telemetry,update,userDataSync,tunnel}/electron-browser/` | Desktop telemetry/update/cloud-sync/tunnel and connectivity integrations. | Telemetry and crash reporting off; no Microsoft Marketplace, Settings Sync, Copilot, tunnels or in-app updater. GitHub Releases are the distribution update path. Use Android `ConnectivityManager` only if a real workbench service needs metered-network state. |
| `src/vs/workbench/contrib/*/electron-browser/` and `src/vs/sessions/**/electron-browser/` | Feature-specific desktop overrides, including browser views, dialogs/files, external terminal, issue reporting, keybindings, localization, logs, MCP, remote/tunnels, screenshot/process tools, sessions/chat/voice, tasks, terminal, webviews and workspaces. | Build the browser/server variants where present. Replace OS-facing actions with the Android mechanisms above. Do not bundle or activate Microsoft-hosted Copilot/voice/tunnel/session integrations. For a feature with no browser implementation, record the feature and closest replacement in this file before disabling it. Test developer commands, menus, keyboard shortcuts, extension webviews and workbench settings independently. |
| Any `*/test/electron-*` directory | Electron-only tests and fixtures, not runtime features. | Exclude test code from APK/runtime packages; cover corresponding behavior with web/server CI and Android instrumentation/device tests. |

This is a source-family map for the Electron-specific implementations found by scanning `src/vs`; it is not an assertion that every desktop feature already has a working web counterpart. The exact Android gaps are to be updated here as each feature is exercised at its stage gate.

## Acceptance baseline (all unverified)

- Keep the desktop workbench composition and interactions: activity bar, sidebar, editor groups/tabs, panel, status bar, Command Center, command palette, menus, themes, icons, settings, Developer commands and Source Control. Touch support is additive; do not create an Android-only redesign.
- Preserve all built-in language extensions, TextMate grammars and semantic highlighting. At Stage 3, add the supplied settings example unchanged as `docs/sample-settings.json` and test Settings UI ↔ `settings.json` round-tripping, including settings for extensions that are not installed.
- Keep the built-in Git extension and graph/timeline UI. Use the real bootstrap Git for clone/fetch/pull/push/branch/merge/stash; use Kodra's `github` auth provider and credential helper for HTTPS credentials. No custom Git UI or REST-based replacement for Git operations.
- Bundle only the named upstream extensions after pinning sources and checking their licenses: `esbenp.prettier-vscode`, `PKief.material-icon-theme`, `ritwickdey.LiveServer` (localhost; open the Android default browser by Intent), and `ms-python.python` without Pylance. Do not redistribute proprietary `ms-vscode.cpptools` language-server/debugger binaries; provide bootstrap clangd/LLDB and document differences. Check the license of `github/vscode-pull-request-github` before bundling it. Port `icrawl.discord-vscode` only at its separate gate, preserving its settings/commands and using the requested native Discord Social SDK; ask for the application ID and SDK AAR only then. Record each decision in `docs/EXTENSIONS.md`.
- Tablet layout remains desktop-like. Phone portrait may collapse the sidebar by default; every deviation must be documented. Verify long-press context menus, pinch zoom, an extra-keys row (Esc, Tab, Ctrl, Alt and arrows), hardware shortcuts, IME composition, edge-to-edge/cutouts and keyboard-driven resize on devices. Enable WebView debugging only in debug builds and document `chrome://inspect` access.
- The owner chose Android's system picker for Open File/Open Folder, and the VS Code simple dialog for Save As/Select Folder/Git Clone. The system-picker bridge must produce usable POSIX paths for supported storage providers; unsupported content-only URIs must fail with a clear explanation rather than be treated as local paths.
- Full-screen/insets, service notification, stop action, background reconnection, process restart, wake lock and per-device battery/phantom-process instructions require explicit CI/device evidence before being called working.

## Build and runtime findings

- `build/gulpfile.reh.ts` defines `vscode-reh` and `vscode-reh-web` tasks. Its target list includes `linux-arm64` but no Android/bionic target. The Linux task downloads and packages the upstream Linux Node binary, native extensions and platform dependencies; this is a Linux build, not an Android executable.
- `build/azure-pipelines/linux/steps/product-build-linux-compile.yml` builds the REH and REH-web packages and checks Linux `GLIBC`/`GLIBCXX` requirements. `.github/workflows/kodra-reh.yml` builds Linux ARM64 REH and REH-web directories; successful run `45707121359` verified both package identities/architectures, the executable launcher, the absent tunnel metadata/CLI and Copilot extension, uploaded both artifacts, and then ran both packaged servers on a native ARM64 runner to check the loopback bind, port-0 handoff, token enforcement and served workbench content. The artifact and startup gates are evidenced, but these are Linux/glibc packages only. Limited local source/transpile/type-check and server-test evidence is recorded above. This checkout still has no Android Gradle project or Android SDK/Java toolchain.
- `vscode-reh-web` builds the Node server and serves `src/vs/code/browser/workbench/workbench.html`. `vscode-web` (`build/gulpfile.vscode.web.ts`) is a browser client package, not the local extension-host server. The separate `build/next/MOBILE.md` target is an isolated **Agents** web package; it is not a native Android editor shell and is not the Kodra build target.
- `remote/package.json` pins `nativeBuild.target=24.22.1` and 51 deps. The closure is now fully triaged in `kodra/deps/INVENTORY.md` (from `build/kodra/inventoryNativeDeps.ts`): `rebuild=5` (`node-pty`, `@parcel/watcher`, `@vscode/native-watchdog`, `@vscode/spdlog`, `@vscode/sqlite3` — NDK r26+ `aarch64-linux-android28`), `replace=2` (`kerberos`→omit, `ripgrep-universal`→bootstrap `rg`), `omit=2` (Windows-only), `binary=42` (pure JS/WASM, keep). Unknown=0. See `kodra/BOOTSTRAP.md` + `kodra/TOOLCHAIN.md` for the Termux-style `$PREFIX` and NDK build spec; `kodra/prefix-layout.json` declares the on-device env (`HOME`, `PREFIX`, `LD_LIBRARY_PATH`). CI now asserts the inventory stays in sync.
- `src/vs/server/node/serverEnvironmentService.ts` exposes host, port, token-file, telemetry and data-directory options. `serverConnectionToken.ts` supports a mandatory token from a file and validates each request. `remoteExtensionHostAgentServer.ts` prints the token in its startup URL; server startup output therefore needs redaction at the Kotlin process boundary. The exact `127.0.0.1` binding and port-0 handoff still require a packaged-server integration test.
- `src/vs/code/browser/workbench/workbench.html` already has mobile metadata but sets `user-scalable=no`; pinch zoom is deliberately disabled in this template. Touch long-press, pinch-to-zoom, IME composition, cutouts, keyboard resizing and compact phone layout are acceptance tests, not verified properties of the existing page.
- `remote/web/package.json` includes browser workbench libraries (including xterm.js and TextMate); it is not the source of a native runtime or terminal process. Android/bionic native components must remain local to the APK/bootstrap.

## Branding, services and licensing findings

`product.json` now carries Kodra identity (`Kodra`, `kodra`, `.kodra`, Kodra server/data names, the `kodra` URL protocol, and canonical Kodra license/report links) and disabled telemetry. It restores pinned built-in JavaScript debug/profile extensions: `ms-vscode.js-debug-companion` 1.1.3, `ms-vscode.js-debug` 1.140.1 and `ms-vscode.vscode-js-profile-table` 1.0.11. Each exact upstream tag has an MIT license. The default Copilot agent, its account endpoints/scopes, voice endpoint, and external Microsoft webview CDN template have been removed. `src/vs/base/common/product.ts` now models `defaultChatAgent` as optional; the default-account service skips provider setup and opens its initialization barrier when it is absent, and Copilot onboarding/status UI is gated. Copilot-specific gallery/uninstall paths and the About version display are also guarded. The REH packager omits the built-in `extensions/copilot` extension and its ripgrep shim when the default agent is absent; Agent Host now also registers the Copilot provider only for products that configure `defaultChatAgent`. The owner confirmed `https://github.com/Sonix-Devs/Kodra` as the canonical Kodra repository URL for product links.

This does **not** yet prove that all Copilot/Microsoft-hosted code is absent: `remote/package.json`, the server/workbench, and Agent Host still contain shared Copilot code/dependencies. The source `product.json` retains `tunnelApplicationName` and Win32 tunnel mutex metadata for desktop packaging consumers. The REH packager now strips the tunnel application name and Win32 tunnel mutex fields from generated server product metadata when `tunnelApplicationConfig` is absent, while leaving the source product file intact. The updated workflow also asserts that the REH packages contain neither those metadata keys nor `bin/kodra-tunnel` or `extensions/copilot`; runs `45676800604`, `45678058972`, `45688370992` and `45707121359` passed those assertions and additionally ran both packaged servers. Local archive extraction and outbound network observation remain blocked in this sandbox. The product has no `extensionsGallery`, explicit updater URL, or crash-reporter endpoint; the Extensions view and network behavior have not been runtime-verified. Stage 1 must inspect the finished packages, verify the Extensions view has no Marketplace categories/results, and establish that no optional path contacts an unwanted service. No service may be inferred safe solely from a missing `product.json` key.

Keep the root MIT `LICENSE.txt` and `ThirdPartyNotices.txt`. Stage 0 did not bundle or license-review extensions. The three restored JavaScript debug/profile extensions are pinned in `product.json`, and GitHub's license metadata at each exact upstream tag (`v1.1.3`, `v1.140.1`, `v1.0.11`) identifies them as MIT; complete the extension/source/notice inventory for the remaining requested bundles before packaging. In particular, the requested Git binary brings GPL obligations; keep Kodra source public and document bundled components and license obligations in README/docs before release.

## Requested Git experience audit

The built-in Source Control Graph is in core workbench code, not a custom Git UI: `src/vs/workbench/contrib/scm/browser/scm.contribution.ts` registers the “Graph” view inside the Source Control container. In this checkout it is visible when `scm.historyProviderCount` is nonzero and does not set `hideByDefault`; Git supplies a history provider through `extensions/git/src/historyProvider.ts`. The inspected `scm.graph.*` settings (`pageOnScroll`, `pageSize`, `badges`, incoming/outgoing changes) tune graph behavior; none is an enable/disable switch. Therefore no extra graph-enable setting is identified for this revision. Keep the built-in Git extension and its history provider intact, and verify graph visibility with a real repository and the packaged Git binary at the Stage 4 gate. Timeline remains the normal workbench Timeline view/provider path.

## Gate 0 report

### Done

- Audited the Electron startup/renderer/shared-process areas, REH server entrypoints and token handling, the REH/web build tasks and package dependencies, `remote/`, `product.json`, and the Source Control Graph registration.
- Recorded the Android shell/runtime architecture, an Electron-to-Android replacement map, the Android ABI/build risks, branding/service work, and stage progress in this document.

### Verified (static evidence only)

- The browser workbench is a separate entry from the Electron workbench and uses the shared web workbench (`src/vs/code/browser/workbench/workbench.ts`).
- REH/web Gulp targets include Linux ARM64 but not Android/bionic; the Linux package incorporates upstream Node/native dependencies (`build/gulpfile.reh.ts`, `remote/package.json`).
- The server supports explicit host/port/token-file options; its default token persists and its startup URL contains the token (`src/vs/server/node/serverEnvironmentService.ts`, `serverConnectionToken.ts`, `remoteExtensionHostAgentServer.ts`).
- The source tree contains no Android Gradle project, and this sandbox has no Java, Gradle, Android SDK or `adb`. No Android APK, Android runtime, or device behavior has been verified; limited Stage 1 local validation is recorded above.
- The Source Control Graph view has no dedicated enable setting in the inspected source and is registered for visibility when a history provider exists (`src/vs/workbench/contrib/scm/browser/scm.contribution.ts`).

## Stage 2 verification (2026-11-26 — scaffold complete)

- `node build/kodra/inventory-to-markdown.mjs` regenerates `kodra/deps/INVENTORY.md` and CI gates it with `git diff --exit-code`; latest file covers all **51** deps from `remote/package.json` with **0 unknown** (`rebuild=5, replace=2, omit=2, binary=42`).
- `kodra/TOOLCHAIN.md` specifies the NDK r26+ `aarch64-linux-android28` build for Node 24.22.1 and the 5 `rebuild` addons (`node-pty`, `@parcel/watcher`, `@vscode/native-watchdog`, `@vscode/spdlog`, `@vscode/sqlite3`) with `android_ndk_path` + `termux-elf-cleaner` relocatable `$PREFIX`. `kerberos` is documented as omitted (Enterprise GSSAPI), `ripgrep-universal` is replaced by bootstrap-built `rg`.
- `kodra/prefix-layout.json` locks `$PREFIX=/data/data/dev.sonixdevs.kodra/files/usr`, `$HOME=/data/data/dev.sonixdevs.kodra/files/home`, `TMPDIR`, `LD_LIBRARY_PATH` and the SAF bridge for `/storage/emulated/0/Kodra`.
- `git diff --check` still passes; `kodra/deps` triage is now **zero-unknown** (previously 41). No bionic Node or native `.node` has been built — this sandbox has no NDK, and no APK/device run exists (see *Not proven* below).

**Not proven by this scaffold:** no NDK build has executed, no `prefix` has been installed on a device, no `node-pty` fork has run on bionic. Device CI must still prove `$PREFIX/bin/node --version`, `$PREFIX/bin/bash -c 'echo ok'` and a `node-pty` PTY smoke under the app UID (see `kodra/BOOTSTRAP.md` § Verification). The glibc Linux REH package remains the reference only.

### Blocked / unverified

- No Android build, bionic runtime, `node-pty`, Git binary, server launch, WebView security/origin handling, foreground-service survival, permission flow, keyboard/IME, touch, picker, Git UI, or on-device behavior can be verified from this audit.
- The Linux ARM64 build is not interchangeable with Android/bionic. The complete native dependency closure and feasibility of rebuilding it remain to be proven in Stage 2 CI/device work.
- The owner selected Android's system picker for Open File/Open Folder and the VS Code simple dialog for Save As/Select Folder/Git Clone. The remaining implementation risk is SAF URI-to-POSIX path mapping: only filesystem-backed paths may be passed to the local server. Verify the supported providers on device and explain/reject content-only URIs without data loss.

### Owner decisions recorded

The answers below resolve the open product/distribution questions. Stage 1 has been approved and is now in progress; work is limited to rebranding, disabling Microsoft-hosted services, and the Linux ARM64 REH/REH-web GitHub Actions build.

1. Confirmed **targetSdk 28 and GitHub Releases only**, not the Play Store.
2. Chose Android's system picker for Open File/Open Folder; chose the VS Code simple dialog for Save As, Select Folder and Git Clone.
3. Confirmed `https://github.com/Sonix-Devs/Kodra` as the canonical product-link URL. No client ID, keystore, OAuth secret, Discord ID or SDK file is needed at Stage 0; request these only at their relevant gates.

- Owner decision 2026-11-27: applicationId is `dev.sonixdevs.kodra`; canonical repository is https://github.com/Sonix-Devs/Kodra. CI uses Android 35, Gradle 8.9, android-actions/setup-android@v4.0.4.

## 2026-11-27 — GitHub sign-in belongs to an extension, not to the desktop

| Question | Decision | Why |
| --- | --- | --- |
| Where does the `github` provider come from? | `kodra/extensions/kodra-github-auth`, a workspace extension shipped inside the REH payload | The Accounts menu, the Git extension and every GitHub-aware extension ask for the provider id `github`. Only an extension can register one. |
| What happens to the upstream `github-authentication` extension? | It is deleted from the payload by the staging script | It registers the same id. Two registrations would make the winner depend on scan order, and the upstream one cannot reach the Keystore. |
| How does the extension get a token? | `token` / `signin` / `signedin` operations on the loopback credential channel | The channel already hands the same token to `git`. Anything that can read the 0600 secret runs as the app's UID and could obtain the token from the helper anyway; refusing the extension host would only mean no extension could call the GitHub API. |
| Where is the token? | Only as Keystore AES-GCM ciphertext plus its IV | A fork without a native keyring would put a SecretStorage token in a plain file. |
| Who shows the first-run dialog? | `kodra/extensions/kodra-welcome`, modal, two buttons | The upstream welcome page tours desktop features. No Google/Apple/Microsoft entries: they need OAuth clients this fork does not have. |
| Which upstream files changed? | None for this feature | The payload carries the extensions, the server exports `KODRA_PREFIX`, and the app answers three more operations on a channel it already served. The patch list stays limited to build/product integration. |

What this does not prove: a real Device Flow against github.com needs
`github.oauth.clientId` in `local.properties` (or `GITHUB_OAUTH_CLIENT_ID` in CI). Without
it, `signin` answers `error no GitHub OAuth client id…`, the dialog says so, and nothing
else in the build depends on the provider — that is the Blocked-on-owner part.

## 2026-11-27 — AAPT2 decompresses `.gz` assets, so a payload must not be called `.tar.gz`

The staging step wrote `bootstrap.tar.gz` and `reh-web.tar.gz`; the APK contained neither
name, and the job log offered no error. Listing the merged assets settled it:

```
merged-assets: README.md bootstrap.tar(157204480) bundle-manifest.properties \
               reh-web.part000(94371840) reh-web.part001(15862525) settings.json
apk-assets:    assets/README.md assets/bootstrap.tar(157204480) assets/reh-web.part000 …
```

AAPT2 gunzips an asset whose name ends in `.gz` and stores the result without the suffix. The
archive was in the APK the whole time — as `bootstrap.tar`, 157 MB, with a name nothing looked
for. `noCompress` did not change that, and it never could: the problem was the file name.

The pipeline therefore always splits: `bootstrap.part000`, `reh-web.part000`, … The manifest
lists the parts, the installer joins them in order and verifies the whole payload's length and
digest. A payload small enough for one part simply produces one.

What this does not prove: install-time behaviour on a device — the unpack still has to be
driven by the app, and that needs a device or the emulator step that does not exist yet.

## 2026-11-27 — the chroot's prefix is a mount, and the smoke test has to survive its absence

The first two Android-userland smoke runs failed on their first line:
`no bionic node at /data/data/dev.sonixdevs.kodra/files/usr/bin/node`. The payload was not at
fault. The step's own listing settled it:

```
host prefix build-out/rootfs/data/data/dev.sonixdevs.kodra/files/usr: bin etc include lib …
prefix carries bin/node (56758432 bytes)
```

`android-runtime.sh install` bind-mounts the rootfs's `files/` into the chroot. When that
mount is not in place, every device path inside the chroot is an empty directory — the file
is on the host and invisible to the thing under test. The step now reports which case it is
in, and copies the prefix into the chroot when the mount is missing, so the smoke test
measures the payload rather than the mount.

`continue-on-error: true` also meant the *step conclusion* read `success` while the step had
failed: only the annotations showed it. That is why every claim in this repository's status
tables names an annotation or a run id rather than "the job is green".

## 2026-11-27 — the pre-flight was the bug: `chroot … test` and a self-copy

The third attempt at the Android-userland smoke failed in a way that looked like progress:

```
the chroot cannot execute /data/data/dev.sonixdevs.kodra/files/usr/bin/node; copying the prefix in
could not place the prefix inside the chroot
```

Both lines are wrong. `sudo chroot <root> test -x <path>` is not a reliable probe: if the
chroot's `test` is missing or behaves differently the check fails while the binary is fine —
and the same chroot ran `$PREFIX/bin/bash` successfully in the probe job. The fallback copy
then failed for a structural reason: `$chroot_root$prefix` **is** the mount target of the
rootfs prefix, so `cp -a "$host_prefix/." "$chroot_root$prefix/"` copies a directory into
itself.

What remains is the honest arrangement:
* `android-runtime.sh run()` re-establishes the bind mount and reports which case it is in.
* `smoke-server.sh` is the only judge, because it runs inside the chroot.
* Its first check now prints the prefix listing, `prefix/bin`, the uid and the machine, so a
  failure distinguishes "file absent" from "not executable" from "prefix invisible".

## 2026-11-27 — first real device launch: an origin rule that is not a rule

The debug APK installed on a Xiaomi tablet and died in `onCreate`:

```
java.lang.IllegalArgumentException: allowedOriginRules http://127.0.0.1:* is invalid
  at androidx.webkit.WebViewCompat.addWebMessageListener
  at dev.sonixdevs.kodra.MainActivity.onCreate(MainActivity.kt:153)
```

`addWebMessageListener` takes *origins*, and an origin has a port; `*` is only legal for the
host part. Two things were wrong, not one:

1. The rule itself. A port wildcard is rejected outright, so the listener has to be registered
   for the origin the server actually bound to — which is only known once the server has bound
   (it asks for port 0). Registration therefore moved from `onCreate` to just before `loadUrl`,
   the one place that runs after the binder delivers the port and before the page exists.
2. The assumption behind it: that a rule could be written before the port existed. With `*`
   as a fallback (an older provider may refuse an IP literal) the rule no longer protects
   anything, so the check moved into the listener: every message's `sourceOrigin` is compared
   with the exact bound origin by `OriginRule`, which has unit tests on the JVM. The wildcard
   fallback now narrows nothing.

Two more failures were waiting behind that one, both invisible until the crash was fixed:

* `android:usesCleartextTraffic="false"` with targetSdk 28 disallows cleartext everywhere,
  including `http://127.0.0.1:<port>`. The WebView would have refused the workbench page with
  `ERR_CLEARTEXT_NOT_PERMITTED`, which reads as "server unreachable". A network security
  config now permits cleartext for `127.0.0.1` and `localhost` only.
* A notification small icon taken from `mipmap/ic_launcher` is a full-colour bitmap where the
  platform wants a silhouette; `startForeground` now uses a dedicated glyph drawable and goes
  through `ServiceCompat` with the declared `dataSync` type.

And the structural gap the crash exposed: a launch failure produced a notification that said
"see logs" and nothing on screen. Now an uncaught-exception handler writes
`crash.log` (app external files dir and, best effort, `/storage/emulated/0/Kodra/`), the next
launch opens on that text with a Copy button, and the service broadcasts the stack trace of a
failed unpack or a node that cannot execute, which the activity renders as an error screen.

The emulator job (`launch-test` in `kodra-android.yml`) exists because none of this was
reachable from CI: lint does not run the app and the unit tests never construct a WebView. It
cannot run node — the payload is arm64 and the emulator is x86_64 — so its required outcome is
the opposite: the app must *reach the error screen* and stay alive. That is the arm64/x86_64
mismatch doing the work of a fault injection test.

### The audit the crash made necessary

The origin rule was one of four launch-time failures. The other three, found by reading every
API call in `onCreate`, `KodraApp`, `KodraService`, `ServerProcess` and `BootstrapInstaller`:

* **No `INTERNET` permission.** Android gates `socket()` and `bind()` on it whatever the
  address is, so the loopback server could never have listened and the credential channel could
  never have accepted a connection. The symptom would have been "the server did not bind within
  60s" with nothing pointing at the manifest, and the emulator cannot catch it because node
  does not execute on x86_64 at all.
* **Cleartext.** `usesCleartextTraffic="false"` with targetSdk 28 refuses
  `http://127.0.0.1:<port>` — the WebView's own page. A network security config now permits
  cleartext for loopback only.
* **The foreground notification icon** was `mipmap/ic_launcher`, a full-colour adaptive icon
  where the platform wants a silhouette; `startForeground` now takes a dedicated glyph and goes
  through `ServiceCompat` with the declared `dataSync` type, which is what Android 14 requires
  even though targetSdk 28 does not enforce it yet.

Checked and left alone: `targetSdk 28` keeps exec from app-private storage legal (29+ forbids
it), `MANAGE_EXTERNAL_STORAGE` follows the `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`
intent with a fallback for API 30- and `Environment.isExternalStorageManager()` for 30+,
`POST_NOTIFICATIONS` is requested only on 33+, `registerReceiver` uses `RECEIVER_NOT_EXPORTED`
on 33+ and the deprecated form below it, and notification channels exist before the service
posts anything (`KodraApp` creates them first).

## 2026-11-27 — chroot: solved. The server, not the mount, is what fails now

The bind-mount question that ate four two-and-a-half-hour runs was not the mount. Once the
host-side pre-flight was removed (it was answering a question about the host) and `run()`
re-established the mount itself, the chroot executed the prefix's node — the smoke's own log
line says `node runs: ...` — and then stopped at the next real problem:

```
failure | smoke-server | the server exited before binding: linker: Warning: "…/libc++_shared.so"
          unused DT entry: … (ignoring)  WARNING: linker: … (ignoring)
```

So the binding failure is `server-main.js` ending before it prints a port, with nothing of its
own in the log. That is a different bug and it is not the chroot. The smoke now tries the full
flag set, and a second time with only `--host/--port/--connection-token-file`, reporting both
logs — the difference between "an argument it rejects" and "a crash before its first line" is
what the next annotation has to say.

Time-box (owner): one more hour on the chroot problem; it is closed here, and the remaining
smoke failure is tracked as "server exits before binding", not as a blocked approach.

## 2026-11-27 — "Blocked: the REH server exits before binding in the Android userland"

State of the smoke test, after the mount question was closed:

* The prefix **is** visible inside the chroot and its `node` **does** execute there: the run
  logs `node runs: …` and the server process starts.
* `node "$reh/out/server-main.js" --host 127.0.0.1 --port 0 --connection-token-file …` exits
  **1** immediately, writing 333 bytes to its log — two bionic linker warnings about an unused
  DT entry in `libc++_shared.so` and nothing of its own. A second attempt with only
  `--host/--port/--connection-token-file` behaves the same.
* The next run adds `--log trace` and prints the head of both logs plus the `VSCODE_LOGS`
  directory, which is where the server writes when it fails this early.

One measured detail worth keeping: inside the chroot, `test -x` reports **NOEXEC** for the very
same `-rwxr-xr-x … bin/node` that the script then executes successfully. The check is not
usable as a probe — execute the binary and read its exit status instead. That false negative is
what the four pre-flight attempts were chasing.

Status: **Blocked: REH server exits before binding in the Android userland.** Not the chroot,
not the mount, not the payload digest. It is a server-start bug under bionic and it is worth
less time than the device test (owner's call), so it is parked here with the trace flags in
place rather than guessed at.

## 2026-11-27 — the answer: node was built without ICU

Both the tablet and the bionic smoke died the same way — the server exiting in milliseconds
with nothing but two linker warnings — and the fix that revealed it was making the process's
console output synchronous (a `--require` preload, `kodra/bootstrap/lib/preload-exit.cjs`).
The first run with it printed the whole story in one line:

```
[kodra-preload] uncaught: SyntaxError: Invalid regular expression:
  /[a-zA-Z0-9_<>\-\./\\:\*\?\+\[\]\^,#@;"%\$\p{L}-]+/uy: Invalid property name in character class
    at compileSourceTextModule (node:internal/modules/esm/utils:319:16)
```

`--with-intl=none` removed ICU, and **V8 needs ICU to compile a Unicode property escape**.
The server's ESM module loader validates file URLs with exactly that regex, so it threw during
module compilation, before any logging existed, and `process.exit()` took the message with it.

Three consequences, all now in the tree:

* `kodra/bootstrap/packages/node.sh` builds with `--with-intl=small-icu`: ICU from the bundled
  sources with character data and English, no `icupkg` host tool and no 30 MB data download,
  which is what `\p{...}` and the workbench's `Intl` calls need.
* `smoke-server.sh` opens with a named check for it — `new RegExp("[\\p{L}]", "u")` plus an
  `Intl` test — so this class of bug can never again look like "the server exited".
* The app runs the server with the preload preloaded and `--trace-exit --trace-uncaught`, and
  puts the exit code, the output tail and the server's own log on the error screen; the same
  report is appended to `files/logs/server.log`.

The lesson worth keeping: an exit status and a stack are not diagnostics unless the process's
output survives the exit, and a build flag that "keeps a dependency out" can remove a
capability the consumer assumes is part of the language.
