# Kodra device checklist

Everything in this file needs a physical Android device. The CI evidence (bootstrap run
`46311015291`, APK run `46669619015`, whose emulator job installs and launches the APK)
proves the payload
runs under Android's bionic userland on a runner; it does not prove SELinux, the app
sandbox, an OEM kernel, 16 KB pages, or a WebView that is not the runner's.

Work top to bottom. Each step says what to do, what it proves, and — if it fails — exactly
what to send. Send `adb logcat -d > logcat.txt` with every failure, **plus** the extras
named for that step; a screenshot alone cannot show which process died.

Before you start:

```bash
adb install -r kodra-debug-apk.apk
adb logcat -c                       # clear, so a report starts at the launch
adb shell settings put global window_animation_scale 0   # optional, steadier frames
```

If the app dies before it can draw anything, it now writes down why itself: the stack trace
goes to `Android/data/dev.sonixdevs.kodra/files/crash.log` and, when all-files access has been
granted, to `/storage/emulated/0/Kodra/crash.log`. The next launch opens on that report with a
**Copy log** button, so a report can be pasted from the tablet without a cable. A failure in
the first-run unpack or in starting the server gets the same treatment on the spot, with the
cause as the headline instead of a blank screen.

Filters used below (`-s` matters: the app logs under these tags):

```bash
adb logcat -s KodraBootstrap:* KodraService:* KodraCredentials:* KodraSettings:* chromium:*
```

---

## 1. First launch installs the payload

**Do:** fresh install (uninstall first if a previous build was installed), launch, watch
the progress screen.

**Expect:** "Preparing Kodra…" with a phase label and a moving percentage, then the
workbench. Under one minute on a modern device; several minutes on eMMC.

**Proves:** the two archives verify (sha256 + size) and extract on a real device, which
uses a different filesystem and a different `AssetManager` than the runner.

**If it fails, send:**
- the phase label and percentage where it stopped (screenshot); the error screen has a
  **Copy log** button, which is enough on its own,
- `Android/data/dev.sonixdevs.kodra/files/crash.log` if the app closed instead of showing
  the error screen,
- `adb shell run-as dev.sonixdevs.kodra ls -la files/ files/usr files/usr/bin`,
- `adb shell run-as dev.sonixdevs.kodra cat files/bootstrap/version`,
- `adb logcat -d -s KodraBootstrap:*` (the installer logs the failing asset and both digests).

## 2. The server starts from the unpacked prefix

**Expect:** notification "Kodra is running" with `127.0.0.1:<port>`, and the workbench
loading in the WebView.

**Proves:** bionic `node` runs under the app's SELinux domain (not just in a chroot as
root, which is what CI does), and the REH server binds loopback.

**If it fails, send:**
- `adb shell run-as dev.sonixdevs.kodra ls -la files/usr/bin/node files/usr/lib/node_modules/kodra-reh/out/server-main.js`,
- `adb shell run-as dev.sonixdevs.kodra cat files/token | wc -c` (must be non-zero),
- `adb logcat -d -s KodraService:*`, and the notification text.

## 3. Workbench loads and the editor works

**Do:** open a file, type, undo, save (`Ctrl+S` from the extra keys row).

**Proves:** the WebView, the workbench layout and the file service round-trip.

**If it fails, send:** screenshot, `adb logcat -d -s chromium:*`, and the WebView console
(debug builds enable `chrome://inspect` — attach and copy the console).

## 4. The integrated terminal opens bash from the prefix

**Do:** `Ctrl+\`` (backtick) or the Terminal menu.

**Expect:** a prompt, `echo $PREFIX` prints `/data/data/dev.sonixdevs.kodra/files/usr`,
`bash --version` reports `aarch64-unknown-linux-android`, `node -v` prints `v24.22.1`.

**Proves:** node-pty loaded the bionic build (not a glibc prebuild) and forked a shell
inside the app sandbox.

**If it fails, send:**
- `adb shell run-as dev.sonixdevs.kodra ls -la files/usr/lib/node_modules/kodra-reh/node_modules/node-pty/build/Release/`,
- `adb logcat -d | grep -iE "pty|posix_spawn|avc"`,
- the terminal's own error toast text (screenshot).

## 5. git: version, init, commit, clone

**Do:** in the terminal:

```bash
git --version
mkdir -p ~/t && cd ~/t && git init -q && echo hi > a.txt && git add a.txt
git -c user.email=a@b -c user.name=Kodra commit -qm first && git log --oneline
```

**Expect:** `git version 2.47.1`; the commit appears. Then, signed in (step 6), clone a
private repository: `git clone https://github.com/<you>/<private>.git`.

**Proves:** the bundled git executes, and the credential helper's loopback channel hands
it the Keystore-held token without a plaintext copy on disk.

**If it fails, send:**
- `git clone` output in full,
- `adb shell run-as dev.sonixdevs.kodra cat files/usr/etc/kodra/credential-port` (a number),
- `adb shell run-as dev.sonixdevs.kodra ls -la files/usr/bin/git-credential-kodra files/usr/libexec/kodra/git-credential.js`,
- `GIT_TRACE=1 GIT_CURL_VERBOSE=1 git clone …` output (redact the token if one ever appears — it must not).

## 6. GitHub sign-in (Device Flow)

**Do:** Accounts → Sign in with GitHub. A code and a URL appear; open the URL in the
device browser, approve, return to Kodra.

**Proves:** the Device Flow works against the real GitHub endpoint, and the token round
trips through the Android Keystore.

**If it fails, send:** the code shown (screenshot, it expires), and
`adb logcat -d -s KodraAuth:* GithubAuth:*`.

**Blocked on owner:** without `github.oauth.clientId` in `local.properties` (or
`GITHUB_OAUTH_CLIENT_ID` at build time) the app reports "not configured" — that is the
expected state, not a failure.

## 7. Source Control, Git graph and Timeline

**Do:** open the folder from step 5, change a file, stage, commit from the Source Control
view; open the Git graph view; open Timeline for the file.

**Proves:** the built-in Git extension runs against the bundled binary, not a stub.

**If it fails, send:** screenshot of the SCM view, `adb logcat -d | grep -i "git "`, and
`git -C <folder> status --porcelain=v2` output.

## 8. File dialogs

**Do:** File → Open File…, File → Open Folder…, then Save As and Git: Clone.

**Expect:** the first two open the **Android picker**; Save As and Clone show the
workbench's own input dialog. Opening `/storage/emulated/0/Kodra` from the picker must
produce that POSIX path in the workbench (not `content://`).

**If it fails, send:** screenshot of the dialog, the path the workbench reports, and
`adb logcat -d -s KodraPicker:* KodraBridge:*`.

## 9. Settings round-trip

**Do:** Settings → search for `prettier.` (not installed) — the keys from the sample must
be listed. Change `editor.fontSize`, reopen Settings, confirm both directions.

**Expect:** no crash, no stripping, comments in `files/user-data/User/settings.json` only
lost when *you* edit the file through the UI.

**If it fails, send:** `adb shell run-as dev.sonixdevs.kodra cat files/user-data/User/settings.json`
and a screenshot.

## 10. Terminal resize, extra keys, long-press, pinch zoom

**Do:** rotate, open the keyboard, press each extra key, long-press a key, pinch in the
editor.

**Expect:** the terminal remaps rows (no clipped prompt), long-press opens the context
menu, pinch zooms the editor.

**If it fails, send:** screen recording (`adb shell screenrecord --time-limit 15 /sdcard/k.mp4`).

## 11. Reconnect after the system kills the app

**Do:** leave Kodra, open several heavy apps, come back after ≥10 minutes.

**Expect:** the notification is still there and the workbench reconnects to the same
server, or restarts within a few seconds without losing the open folder.

**If it fails, send:** `adb shell dumpsys activity processes | grep kodra`,
`adb logcat -d | grep -iE "lowmemory|kill|ANR.*kodra"`, and the notification screenshot.

## 12. Android 12+ phantom process killer

**Do:** run something heavy in the terminal (`node -e "for(;;){}" &`), then start a build.

**Expect:** child processes are not silently killed. If they are, apply the workaround in
`README.md` (§ "Android 12+ and the phantom process killer") and repeat.

**If it fails, send:** `adb shell dumpsys activity service dev.sonixdevs.kodra`,
`adb logcat -d | grep -i "phantom"`.

## 13. Release build (only if you have the keystore)

**Do:** install the release APK from the GitHub Release (not the debug build),
then repeat steps 1, 2, 4 and 5.

**Expect:** identical behaviour; no `android:debuggable`, no WebView debugging.

**If it fails, send:** `adb logcat -d` from launch, and the APK's `versionName`.

---

## 14. The first-run dialog and GitHub sign-in

**Do:** launch the app with no saved state (`adb shell pm clear dev.sonixdevs.kodra`
after step 13, or on a fresh install). Read the dialog. If the build has a GitHub OAuth
client configured, choose **Continue with GitHub**; otherwise choose **Continue Without
Signing In** and then open the Accounts menu.

**Expect:** exactly two buttons and no Google/Apple/Microsoft entry. With a client id, the
browser opens the Device Flow page, the notification shows the code, and after the code is
entered the Accounts menu shows **GitHub** with your login. Without one, the dialog reports
that sign-in is not available in this build and the Accounts menu stays empty.

**Proves:** the provider is registered in the extension host and the token survived the trip
through the Keystore.

**If it fails, send:** `adb logcat -s KodraAuth KodraCredentials`, the text of the dialog, and
the contents of `$PREFIX/etc/kodra/` (names only — never paste the secret):

```bash
adb shell run-as dev.sonixdevs.kodra ls -l files/usr/etc/kodra
```

## 15. The pinned extensions are installed and enabled

**Do:** open the Extensions view and search for `@installed`.

**Expect:** Prettier, Material Icon Theme, Live Server, Go, clangd, Error Lens and Biome,
each with the version in `docs/EXTENSIONS.md`, and **no Marketplace requests** (the workbench
has no marketplace configured). Material Icon Theme is selectable from *File Icon Theme*.

**Proves:** the extensions were unpacked from the payload and the extension host scanned them.

**If it fails, send:** the Extensions view screenshot, and

```bash
adb shell run-as dev.sonixdevs.kodra ls files/usr/lib/node_modules/kodra-reh/extensions
```

## 16. Discord presence reports what is missing

**Do:** run **Kodra: Discord Presence: Status** from the command palette (or
`kodra.discord.status`).

**Expect:** `{"sdk":"missing","applicationId":"missing",…}` in this build. With the owner's
AAR in `app/libs/` and `discord.applicationId` set, the same command reports
`connected:true` and the activity appears on Discord while a file is open.

**Proves:** the presence channel is authenticated and reachable from the extension host.

**If it fails, send:** `adb logcat -s KodraPresence KodraDiscord` and the command output.

---

## 17. Failure reporting

**Do:** install a build, then break it on purpose: `adb shell am force-stop
dev.sonixdevs.kodra`, delete `Android/data/dev.sonixdevs.kodra/files/usr/bin/node` through
`run-as` (debug build only), and launch again.

**Expect:** the workbench never appears, and instead a dark screen with a headline, the stack
trace as selectable text, **Copy log** and **Continue**. On the *next* launch, the previous
crash (written before the process died) appears the same way.

**Proves:** the failure path a tablet without adb depends on — the app explains itself on
screen and the reason can be copied out.

**If it fails, send:** a screenshot of what appeared, and
`Android/data/dev.sonixdevs.kodra/files/crash.log`.

---

## What a good report looks like

For each failing step: the step number, what you expected, what happened, the logcat
file, and any extra named above. One report per step, please — a single bundle of
everything makes the first failure impossible to find.
