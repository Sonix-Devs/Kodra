# Touch, layout and lifecycle: what differs from the desktop

Every deviation below exists because a phone is not a desktop. Each one names the desktop
behaviour, what Kodra does instead, and why the difference is the smaller problem.

## Input

| Desktop | Kodra | Why |
| --- | --- | --- |
| Right click opens the context menu | **Long-press** anywhere in the extra-keys row dispatches a synthetic `contextmenu` `MouseEvent` at the centre of the focused element; the `☰` key does the same with one tap | A WebView has no way to produce a secondary click from a touch, and a long-press that also types is easy to miss. The event is what the editor and the terminal already listen for, so nothing in the workbench had to change. |
| Keyboard shortcuts | Extra-keys row: Esc, Tab, Ctrl, Alt, arrows, Home, End, PgUp, PgDn, `☰`. Ctrl and Alt are **one-shot sticky** modifiers | A phone has no Ctrl; sticky modifiers are the smallest substitute that keeps `Ctrl+C`, `Ctrl+P` and `Alt+←` working. |
| Hardware keyboard | Takes the same path: the row synthesises real `KeyEvent`s and dispatches them to the WebView, so keybindings resolve in the workbench service, not in the app | Two input paths would drift. |
| `Ctrl`+scroll zooms the editor | **Pinch** zooms (WebView `setSupportZoom` + `builtInZoomControls`, controls hidden) | There is no scroll wheel. |
| Window resize | The WebView is `MATCH_PARENT` and the terminal resizes from the real viewport; the soft keyboard reduces it rather than overlaying it | A terminal that does not know the keyboard is up clips the prompt. |

## Phone vs tablet

`smallestScreenWidthDp >= 600` selects the tablet layout. It is the *smallest* width on
purpose: it does not change on rotation, so a folding phone does not get a second layout
mid-session.

| | Phone | Tablet |
| --- | --- | --- |
| Extra-keys row | Scrolls horizontally, 44 dp keys, 13 sp labels, 3 dp gaps | Fits without scrolling, 56 dp keys, 16 sp labels, 6 dp gaps |

Everything else — the workbench layout itself, the activity bar, the panel sizes — is VS
Code's own responsive behaviour, unmodified. Kodra does not reimplement the workbench layout;
it only sizes the row that is not part of VS Code.

## System chrome

| Desktop | Kodra | Why |
| --- | --- | --- |
| Window decorations, title bar | **Immersive mode** by default (edge-to-edge, bars hidden but revealable), switchable in settings | A 6-inch screen cannot spare 100 dp of chrome. |
| Closing the window ends the session | The server runs in a **foreground service** with a `PARTIAL_WAKE_LOCK`; leaving the app does not kill the terminals | Android would otherwise freeze or kill the process within seconds, and a killed `git clone` leaves a half-written repository. |
| Reopen restores the window | Reopen **reconnects** to the same server and the same token; the workbench resumes without reloading the payload | Restarting the server on every resume would lose every unsaved buffer. |
| Battery is unlimited | The wake lock is released with the service, and `docs/BATTERY.md` documents the battery-optimisation exemption and the Android 12+ phantom-process killer | Both are user-visible requirements, not code paths the app can fix itself. |

## What is not implemented, and why

- **Hover.** There is no hover state on touch. Tooltips appear on long-press in the editor
  (the workbench's own behaviour) and not elsewhere.
- **Drag and drop between the workbench and the system.** Moving a file from Files into the
  editor would need a drag handler on the WebView; Android's drag API does not carry the
  workbench's drop payloads.
- **Multi-window split.** The app is a single activity. Split screen works (Android resizes
  it), but two Kodra windows on one device would mean two servers and two tokens.

## Checking it on a device

`docs/DEVICE_TEST.md` steps 9 and 10 cover the extra-keys row, long-press, pinch zoom,
rotation with the keyboard open, and the reconnect-after-kill behaviour. Nothing in this
document has been verified on hardware — the app's CI runs on aarch64 runners, not devices.
