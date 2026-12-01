# Kodra bundled extensions

Stage 5 gate — pin source, verify license, record notice, then bundle.

## Policy

- Keep Kodra source public; document GPL obligations for Git binary separately.
- Never bundle proprietary `ms-vscode.cpptools` language-server/debugger binaries.
- Each extension is reviewed at its exact pinned tag/sha256 (see `product.json` `builtInExtensions`).

## Built-in (already bundled at pinned MIT tags)

| extension | version | sha256 | repo | license | status |
|---|---|---|---|---|---|
| `ms-vscode.js-debug-companion` | 1.1.3 | `7380a890…52de93` | `microsoft/vscode-js-debug-companion` | MIT (`v1.1.3`) | **Bundled** via `product.json` |
| `ms-vscode.js-debug` | 1.140.1 | `7accf785…c1897` | `microsoft/vscode-js-debug` | MIT (`v1.140.1`) | **Bundled** |
| `ms-vscode.vscode-js-profile-table` | 1.0.11 | `a962a1e6…48ae9` | `microsoft/vscode-js-profile-visualizer` | MIT (`v1.0.11`) | **Bundled** |

License metadata checked at each exact tag; `ThirdPartyNotices.txt` updated by `build/gulpfile.reh.ts`.

## Requested (Stage 5 — not yet bundled)

| extension | requested id | notes | next step |
|---|---|---|---|
| Prettier | `esbenp.prettier-vscode` | Formatter, no native binary | Pin repo tag, verify MIT, add to `product.json` builtInExtensions, test `editor.formatOnSave` |
| Material Icon Theme | `PKief.material-icon-theme` | Icons only | Same — verify MIT |
| Live Server | `ritwickdey.LiveServer` | `localhost` HTTP; must open Android default browser via `Intent.ACTION_VIEW` (not WebView) | Verify, patch `host: 127.0.0.1` → Intent, test |
| Python | `ms-python.python` | **Without Pylance** (`ms-python.vscode-pylance` is proprietary) — provide bootstrap `python3` + `clangd` and document gap | Pin `ms-python.python` tag, verify MIT, test `python.defaultInterpreterPath` → `$PREFIX/bin/python3` |
| GitHub Pull Requests | `github.vscode-pull-request-github` | Check license before bundling (GitHub-owned, may be MIT) | License review, then pin |
| C/C++ | `ms-vscode.cpptools` | **Do not bundle** proprietary binaries; provide bootstrap `clangd`/`lldb` and document differences per `PORTING_NOTES.md` | Document only |
| Discord | `icrawl.discord-vscode` | Separate gate, needs native Discord Social SDK + app id (owner to supply) | Wait for SDK AAR + id, then port preserving settings/commands |

## How a requested extension gets bundled (and what "bundled" means here)

No extension is ever fetched from the Marketplace — not at build time, not at runtime.
`product.json` `builtInExtensions` carries a repository URL and a commit; the REH build
clones pinned sources, and the verification step in `kodra-reh.yml` fails the build if a
Marketplace URL appears anywhere in shipped code except as a documentation hyperlink.

Each requested extension therefore needs, in this order:

1. a repository and an exact tag (or commit) — recorded in the table below,
2. its `LICENSE` at that tag, with an SPDX identifier on the allowlist (MIT, Apache-2.0,
   BSD-2/3, ISC, MPL-2.0 only after review),
3. a build that does not download a binary at install time (an extension that fetches a
   language server from a CDN is a product defect here),
4. a line in `ThirdPartyNotices.txt`.

| extension | pinned source | license | status |
|---|---|---|---|
| Prettier (`esbenp.prettier-vscode`) | GitHub, tag pending pin | MIT | Not bundled — pin + license review outstanding |
| Material Icon Theme (`PKief.material-icon-theme`) | GitHub, tag pending pin | MIT | Not bundled; must also be *selectable*: `workbench.iconTheme` is set in the sample settings and the theme picker must list it |
| Live Server (`ritwickdey.LiveServer`) | GitHub, tag pending pin | MIT | Not bundled; needs a patch: its "open in browser" must go through an Android `Intent.ACTION_VIEW`, since there is no desktop browser to spawn |
| Error Lens (`usernamehw.errorlens`) | GitHub, tag pending pin | MIT | Not bundled (pure JS, no patch expected) |
| Biome (`biomejs.biome`) | GitHub, tag pending pin | MIT/Apache-2.0 (check per file) | Not bundled; the extension ships a platform binary — it must be built for `aarch64-linux-android`, or the extension must be shipped with its native search disabled |
| Go (`golang.go`) | GitHub, tag pending pin | MIT | Not bundled; `gopls` and the Go toolchain are not in the prefix yet — the extension must degrade with a clear message rather than spawn a missing binary |
| Draw.io (`hediet.vscode-drawio`) | GitHub, tag pending pin | MIT (bundled drawio is Apache-2.0) | Not bundled |
| Python (`ms-python.python`) + debugpy + python-envs | GitHub, tag pending pin | MIT | Not bundled. **No Pylance** (proprietary): basedpyright replaces it. Needs `python3` and `debugpy` in the prefix |
| Docker (`ms-azuretools.vscode-docker`) | GitHub, tag pending pin | MIT | Not bundled; pointless without a daemon, kept for compose/editing only |
| anycode | owner-supplied source | unknown | **Blocked on owner**: no repository, no license |
| C/C++ | `clangd` + `LLDB` instead of `ms-vscode.cpptools` | llvm (Apache-2.0 WITH LLVM-exception) | **Never bundle cpptools**; the prefix must provide `clangd` and `lldb-server` |

A row moves to "Bundled" only when the build that contains it is green and the artifact
was inspected — an entry in `product.json` is not evidence.

## Process per extension

1. Resolve `repo` + exact tag + `sha256` (from Marketplace vsix or GitHub release)
2. Fetch `LICENSE` at that tag, confirm SPDX is allowlisted (MIT/Apache-2.0)
3. Add to `product.json` `builtInExtensions` (or REH packager allowlist)
4. Run `pnpm run gulp vscode-reh-linux-arm64-min` — extension appears in `extensions/`
5. Verify no `ms-vscode.cpptools` native deps leaked, no telemetry endpoint added
6. Update this file + `ThirdPartyNotices.txt` + `README.md` scope

## Not in this commit

No extension vsix have been added; this file is the Stage 5 source-of-truth for review.

## Discord presence (`icrawl.discord-vscode`)

Requested: port 5.9.2's logic unchanged and replace only the transport.

- **Logic** — settings, activity text rules, idle detection, reconnect — is taken from
  `icrawl/discord-vscode` at tag `v5.9.2` verbatim; the port must not add behaviour.
- **Transport** — instead of a native IPC pipe to the Discord client, the presence
  payload goes over the loopback channel to a Kotlin `DiscordPresenceService`, which owns
  the Discord Social SDK session.
- **Blocked on owner**: the Discord application ID and `discord_partner_sdk.aar`. Neither
  is in the repository and neither can be fabricated; the build must work with both
  absent (the extension reports "not configured", nothing crashes, no notification).
- **License**: the extension is MIT at that tag; the Social SDK is not redistributable
  under that licence and is therefore never committed — it is injected at build time from
  the owner's drop, like the keystore.

## Pinned third-party extensions (no Marketplace)

`kodra/extensions/pinned.json` is the register: each entry names a GitHub repository, an
exact tag and the release asset that tag published. `build/kodra/fetch-extensions.sh`
downloads that asset, checks the sha256 when one is pinned, refuses the extension if its
`package.json` license differs from the pin, unpacks it into the REH tree and records what
was installed in `extensions-manifest.properties`. The payload digest covers the result.

| extension | tag | license | status |
| --- | --- | --- | --- |
| `esbenp.prettier-vscode` | `v12.4.0` | MIT | pinned, fetched in CI |
| `PKief.material-icon-theme` | `v5.40.0` | MIT | pinned, fetched in CI |
| `ritwickdey.LiveServer` | `5.7.10` | MIT | pinned, fetched in CI |
| `golang.go` | `v0.58.0` | MIT | pinned, fetched in CI |
| `llvm-vs-code-extensions.vscode-clangd` | `0.6.0` | MIT | pinned, fetched in CI |
| `detachhead.basedpyright` | `v1.40.2` | MIT | pinned, fetched in CI — analysis runs on the bundled node, so Pylance is not needed |
| `usernamehw.errorlens` | `v3.29.0` | MIT | pinned, **built from source** (`npm ci` + webpack), entry `dist/extension.js` checked |
| `biomejs.biome` | `v3.8.1` | MIT OR Apache-2.0 | pinned, **built from source** (pnpm, `--ignore-scripts`), `out/main.js` + wasm checked |

Digests are pinned on the second run: the releases are served from a CDN host this
development environment cannot reach, so the first CI run reports each digest as an
annotation (`unpinned digest for …`) and the next commit copies it into the pin file. Until
then the tag is the pin and the payload manifest records the digest that was installed.

Extensions that publish no release asset are built from their pinned source tarball: the
fetcher downloads `codeload.github.com/<repo>/tar.gz/<tag>`, checks the digest, runs the
build commands the extension declares, prunes dev dependencies, copies the files the pin
lists as `keep`, and fails unless the declared entry point exists afterwards.

Not shipped, with the reason:

| extension | reason |
| --- | --- |
| `ms-python.python` + `ms-python.debugpy` + `ms-python.vscode-python-envs` | **Blocked on a bionic CPython.** Analysis is covered by basedpyright above, which needs no interpreter, but running and debugging code needs one. The extension itself builds in 1.4 min (`npx gulp prePublishBundle`), so only the interpreter is missing: there is **no Python interpreter in the bootstrap**: `kodra/bootstrap/packages` builds zlib, bash, git, node and node-pty only. Shipping the extension without an interpreter would show a "select interpreter" prompt that cannot be answered. Needs a `python` package in the bootstrap first. Pylance is out either way; basedpyright is the intended replacement. |
| `ms-azuretools.vscode-docker` | The repository is a workspace of extensions with no release asset and `"license": "SEE LICENSE IN LICENSE.md"`; it also talks to a Docker daemon, which a phone does not run. Deferred until there is a `DOCKER_HOST` story. |
| `hediet.vscode-drawio` | **GPL-3.0** — a licence review has to happen before a GPL extension ships inside an APK, and its build is a `yarn` pipeline with webviews and 13 runtime dependencies. Not started. |
| anycode | No upstream repository was identified for this name; it stays unshipped until the owner names the source. |

The Python family, Docker, Draw.io and anycode (see the table above).

## Kodra's own built-in extensions

Two extensions are part of the payload rather than installed from anywhere. Both live in
`kodra/extensions/` and are copied into the REH tree by `build/kodra/stage-apk-payload.sh`,
so the digest in `bundle-manifest.properties` covers them.

| Extension | What it does | Why it is an extension |
| --- | --- | --- |
| `kodra-github-auth` | Registers the `github` authentication provider and the commands `kodra.github.signIn` / `kodra.github.signOut`. Sign-in runs the app's OAuth Device Flow; the token stays in the Android Keystore and is fetched over the app's loopback credential channel. | The Accounts menu and every GitHub-aware extension look up the provider id `github`. The upstream `github-authentication` extension registers the same id, so it is deleted from the payload; two providers with one id would make the winner depend on scan order. |
| `kodra-discord-presence` | Publishes editor activity to Discord through the app's presence channel; see [`DISCORD.md`](DISCORD.md). | The desktop transport is a local Discord IPC socket that Android does not have; only the transport is replaced, the activity logic stays in the extension. |
| `kodra-welcome` | The first-run modal: **Continue with GitHub** or **Continue Without Signing In**, remembered in global state. | The upstream welcome page tours desktop features; a dialog with two real options is what a phone needs. No Google, Apple or Microsoft entries: they need OAuth clients this fork does not have, and a dead button is worse than no button. |

The credential channel is `$PREFIX/etc/kodra/credential-port` + `credential-secret`
(64 hex, 0600). Operations: `get` (git credential), `store`, `erase`, `token`, `signin`,
`signedin`. Everything is refused without the secret, so only processes running as the
app's UID can use it — which is the same trust boundary as the terminal the workbench
already offers.

