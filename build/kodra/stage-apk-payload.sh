#!/usr/bin/env bash
# Stage the APK payload: the bionic prefix and the REH-web package, as two tar.gz
# archives plus a manifest of their digests and sizes, under app/src/main/assets.
#
# It lives in a script rather than inline in the workflow because it is the one step that
# turns two CI artifacts into something the app verifies byte for byte, and it has to be
# runnable — and was run — outside CI while it was being written.
#
# Usage: stage-apk-payload.sh [assets-dir]
# Env:   KODRA_REPO (default Sonix-Devs/Kodra), GH_TOKEN (required for a private repo),
#        KODRA_BOOTSTRAP_ARTIFACT / KODRA_REH_ARTIFACT to pin a specific artifact id.
set -euo pipefail

repo="${KODRA_REPO:-Sonix-Devs/Kodra}"
assets="${1:-kodra/android/app/src/main/assets}"
work="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/kodra-payload"

# Everything goes to a log as well as the console: on failure the last lines are relayed
# as annotations, because the job log itself cannot be read from where this is developed.
log="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/kodra-stage-apk.log"
mkdir -p "$(dirname "$log")"
: >"$log"  # a fresh run must not relay a previous run's tail

# Every line that matters goes through note/die, which write to the log file and the
# console in that order. An `exec > >(tee -a "$log")` was tried first and dropped exactly
# the lines that explain a failure: the process substitution is still buffering when the
# script exits, so the trap's own output — and the last `error:` line — never reach the
# file the relay step reads.
note() { printf 'stage-apk-payload: %s\n' "$*" | tee -a "$log" >&2; }
die() { printf 'stage-apk-payload: error: %s\n' "$*" | tee -a "$log" >&2; exit 1; }
on_error() {
	rc=$?
	printf 'stage-apk-payload: error: failed at line %s: %s\n' "$1" "$BASH_COMMAND" | tee -a "$log" >&2
	printf '::error title=payload::stage-apk-payload failed at line %s (exit %s)\n' "$1" "$rc"
	tail -n 25 "$log" 2>/dev/null | while IFS= read -r line; do
		printf '::error title=payload::%s\n' "${line:0:280}"
	done
	exit "$rc"
}
trap 'on_error $LINENO' ERR

note "workspace $work, assets $assets"
note "shell: $BASH_VERSION; pwd: $(pwd)"
command -v gh unzip tar sha256sum | sed 's/^/stage-apk-payload: tool /' >&2 || true
rm -rf "$work"
mkdir -p "$work" "$assets"

# The newest live artifact with this name, as "<id> <workflow-run-id>". Kept as one
# helper returning a string: `read` on an empty result would abort the script under -e,
# which is exactly how the first version of this step failed.
# Only artifacts whose producing run succeeded are candidates. A cancelled or failed run can
# still have uploaded one — a cancelled bootstrap run yielded a half-written zip whose
# missing bin/node failed staging an hour later, with nothing in the log to say why.
latest_artifact() {
	local name="$1" id run conclusion
	# shellcheck disable=SC2046
	for pair in $(gh api "repos/$repo/actions/artifacts?name=$name&per_page=50" \
		--jq '.artifacts[] | select(.expired|not) | "\(.id):\(.workflow_run.id)"' 2>/dev/null); do
		id="${pair%%:*}"
		run="${pair##*:}"
		conclusion="$(gh api "repos/$repo/actions/runs/$run" --jq '.conclusion' 2>/dev/null || true)"
		if [ "$conclusion" = "success" ]; then
			printf '%s %s' "$id" "$run"
			return 0
		fi
		note "skipping artifact $id: its run $run concluded '$conclusion'"
	done
}

resolve() { # name, pinned-id -> "id run"
	local name="$1" pinned="${2:-}" info
	if [ -n "$pinned" ]; then
		local run
		run="$(gh api "repos/$repo/actions/artifacts/$pinned" --jq '.workflow_run.id' 2>/dev/null || true)"
		[ -n "$run" ] || die "artifact $pinned named by $name does not exist"
		printf '%s %s' "$pinned" "$run"
		return 0
	fi
	info="$(latest_artifact "$name")"
	[ -n "$info" ] || die "no live artifact named $name; run that workflow first"
	printf '%s' "$info"
}

# KODRA_STAGE_SOURCE lets this run against an already-unpacked payload. Artifact zips are
# served from Azure blob storage, which the development sandbox cannot reach, so the
# tar/manifest half of this script is exercised from a local tree instead.
if [ -n "${KODRA_STAGE_SOURCE:-}" ]; then
	note "using pre-unpacked payload from $KODRA_STAGE_SOURCE"
	bootstrap_id="${KODRA_BOOTSTRAP_ARTIFACT:-0}"
	bootstrap_run="local"
	reh_id="${KODRA_REH_ARTIFACT:-0}"
	reh_run="local"
	mkdir -p "$work"
	cp -a "$KODRA_STAGE_SOURCE/bootstrap" "$work/bootstrap"
	mkdir -p "$work/reh"
	cp -a "$KODRA_STAGE_SOURCE/reh/vscode-reh-web-linux-arm64" "$work/reh/"
else
bootstrap_info="$(resolve kodra-bootstrap-aarch64 "${KODRA_BOOTSTRAP_ARTIFACT:-}")"
reh_info="$(resolve vscode-reh-web-linux-arm64 "${KODRA_REH_ARTIFACT:-}")"
bootstrap_id="${bootstrap_info%% *}"
bootstrap_run="${bootstrap_info##* }"
reh_id="${reh_info%% *}"
reh_run="${reh_info##* }"
note "bootstrap artifact $bootstrap_id (run $bootstrap_run)"
note "reh artifact $reh_id (run $reh_run)"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
	{
		echo "| payload | artifact | run |"
		echo "| --- | --- | --- |"
		echo "| bootstrap | $bootstrap_id | $bootstrap_run |"
		echo "| reh-web | $reh_id | $reh_run |"
	} >>"$GITHUB_STEP_SUMMARY"
fi

gh api "repos/$repo/actions/artifacts/$bootstrap_id/zip" >"$work/bootstrap.zip"
unzip -q "$work/bootstrap.zip" -d "$work/bootstrap"
gh api "repos/$repo/actions/artifacts/$reh_id/zip" >"$work/reh.zip"
unzip -q "$work/reh.zip" -d "$work/reh"
fi

# upload-artifact always wraps what it stores in one more zip, so an uploaded .zip file
# arrives as a zip containing that zip. Unwrap when that is what came back.
nested_zip="$(find "$work/bootstrap" -maxdepth 3 -name '*.zip' -print -quit 2>/dev/null || true)"
if [ -n "$nested_zip" ]; then
	note "artifact is wrapped: unpacking $(basename "$nested_zip")"
	unzip -q "$nested_zip" -d "$work/bootstrap-prefix"
fi

# The bootstrap artifact is a zip of the prefix root; the REH artifact is a directory
# upload, so its own name is the top level inside the zip. The unwrap can leave one more
# level of directory around the prefix, so the prefix is located by its node binary rather
# than assumed.
prefix="$work/bootstrap"
if [ ! -d "$prefix/bin" ]; then
	# shellcheck disable=SC2012
	node_bin="$(find "$work" -maxdepth 4 -type f -path '*/bin/node' -print 2>/dev/null | awk 'NR==1')"
	if [ -n "$node_bin" ]; then
		prefix="$(dirname "$(dirname "$node_bin")")"
		note "prefix located at ${prefix#"$work"/}"
	fi
fi
# The REH artifact is a directory upload, so the package sits at whatever depth
# upload-artifact chose; locate the entry point instead of assuming one.
reh_main="$(find "$work/reh" -maxdepth 6 -type f -name server-main.js -path '*/out/*' -print -quit 2>/dev/null || true)"
[ -n "$reh_main" ] || die "REH artifact has no out/server-main.js"
reh_dir="$(dirname "$(dirname "$reh_main")")"
note "REH package at ${reh_dir#"$work"/}"
[ -x "$prefix/bin/node" ] || die "bootstrap artifact has no bin/node"
[ -f "$prefix/bin/npm" ] || die "bootstrap artifact has no bin/npm"
[ -f "$reh_dir/out/server-main.js" ] || die "REH artifact has no out/server-main.js"
command -v file >/dev/null && file -b "$prefix/bin/node" | grep -q 'ARM aarch64' \
	|| note "warning: bin/node does not identify as aarch64"

# The REH package is built for glibc/aarch64 runners. Three kinds of freight are dead
# weight on a bionic device, and the first is the largest file in the archive:
#   node          the glibc binary — the device runs the prefix's bionic node instead
#   bin/          shell wrappers that exec that node
#   prebuilds/**  per-platform binary addons, none of which can load on Android
# Removing them is not an optimisation for its own sake: AAPT2 dropped the 213 MB archive
# from the APK entirely, and a payload the build silently discards is worse than a small one.
if [ -f "$reh_dir/node" ]; then
	rm -f "$reh_dir/node"
	note "pruned the glibc node binary from the REH package"
fi
rm -rf "$reh_dir/bin"
find "$reh_dir" -type d -name prebuilds -prune -exec rm -rf {} + 2>/dev/null || true
find "$reh_dir" -type f -name '*.map' -delete 2>/dev/null || true
# A .node file that is neither the bionic pty.node nor a pure-JS package's build leftover
# would fail to load on the device; list whatever survived so it is visible in the log.
# `| head` is not used here: with a real payload find still has matches to print when head
# closes the pipe, find dies of SIGPIPE, and `pipefail` turns that into a build failure.
survivors="$(find "$reh_dir" -name '*.node' -not -path '*/node-pty/*' | awk 'NR<=20')"
[ -n "$survivors" ] && printf '%s\n' "$survivors" | sed 's/^/stage-apk-payload: surviving native module /' >&2

# node-pty: the REH package ships glibc prebuilds. The bionic build from the prefix is
# the only one that can load on the device, so it replaces the package's own binary and
# the prebuilds are removed — a loader that finds a prebuild first would never reach it.
pty_src="$prefix/lib/node_modules/node-pty/build/Release/pty.node"
pty_dst="$reh_dir/node_modules/node-pty/build/Release/pty.node"
[ -f "$pty_src" ] || die "the bootstrap artifact has no node-pty pty.node; terminals cannot work"
rm -rf "$reh_dir/node_modules/node-pty/prebuilds" "$reh_dir/node_modules/node-pty/build"
mkdir -p "$(dirname "$pty_dst")"
install -m 0644 "$pty_src" "$pty_dst"
note "node-pty: bionic pty.node installed into the REH package"

# Native modules the REH package may still carry from its glibc build. node-pty is handled
# above; anything else that is a .node file would load-fail the same way, so list them now
# rather than discovering them on a device.
native_modules="$(cd "$reh_dir" && find . -path ./node_modules/.cache -prune -o -name '*.node' -print | sort)"
printf '%s\n' "$native_modules" | sed 's/^/stage-apk-payload: native module /' >&2

# Kodra's own extensions ride in the payload: the `github` authentication provider and the
# first-run dialog are part of the build, not user state, so they belong to the REH tree
# that the digest covers. The upstream GitHub authentication extension is removed in the
# same breath — it registers the same `github` provider id, and which one wins would depend
# on scan order.
kodra_extensions="$(cd "$(dirname "$0")/../.." && pwd)/kodra/extensions"
if [ -d "$kodra_extensions" ]; then
	mkdir -p "$reh_dir/extensions"
	for ext in "$kodra_extensions"/*/; do
		[ -d "$ext" ] || continue
		name="$(basename "$ext")"
		rm -rf "${reh_dir:?}/extensions/$name"
		cp -a "$ext" "$reh_dir/extensions/$name"
	done
	note "kodra extensions in the payload: $(ls "$reh_dir/extensions" | tr '\n' ' ')"
else
	note "warning: $kodra_extensions is missing; the payload carries no Kodra extensions"
fi
rm -rf "${reh_dir:?}/extensions/github-authentication"

# Pinned third-party extensions. They come from GitHub release assets of an exact tag —
# never the Marketplace — and the fetch refuses an asset whose declared licence differs
# from the pin, so the payload's contents are reviewable before they are installed.
repo_root="$(cd "$(dirname "$0")/../.." && pwd)"
if [ -x "$repo_root/build/kodra/fetch-extensions.sh" ]; then
	rm -rf "$work/extensions"
	"$repo_root/build/kodra/fetch-extensions.sh" "$work/extensions" ||
		printf '::error title=extensions::the pinned extensions could not be fetched\n'
	for ext in "$work/extensions"/*/; do
		[ -d "$ext" ] || continue
		name="$(basename "$ext")"
		rm -rf "${reh_dir:?}/extensions/$name"
		cp -a "$ext" "$reh_dir/extensions/$name"
	done
	note "third-party extensions in the payload: $(ls "$reh_dir/extensions" | tr '\n' ' ')"
	if [ -f "$work/extensions/extensions-manifest.properties" ]; then
		cp "$work/extensions/extensions-manifest.properties" "$assets/extensions-manifest.properties"
	fi
fi

# One container format for both payloads: same extractor, same verification path.
# A payload larger than 90 MiB is split: AAPT2 silently dropped a 213 MB asset from the
# APK, and parts of a comfortable size are the shape that survives packaging.
rm -f "$assets"/bootstrap*.tar.gz "$assets"/reh-web*.tar.gz "$assets"/*.part
stage_payload() { # name, source tar
	local name="$1" src="$2" limit=$((90 * 1024 * 1024)) file
	mv "$src" "$assets/$name.tar.gz"
	if [ "$(stat -c %s "$assets/$name.tar.gz")" -gt "$limit" ]; then
		split -b 90M -d -a 3 "$assets/$name.tar.gz" "$assets/$name.part"
		rm -f "$assets/$name.tar.gz"
		note "$name: $(stat -c %s "$assets/$name.part000") bytes per part, $(ls "$assets"/"$name".part* | wc -l) parts"
	else
		note "$name: $(stat -c %s "$assets/$name.tar.gz") bytes, one asset"
	fi
	# The manifest names exactly the files that exist, so the installer never guesses.
	# `part*` stays literal when nothing was split; `|| continue` keeps the substitution's
	# exit status at 0, which `set -e` would otherwise read as a failure.
	{ printf '%s\n' "$assets/$name.tar.gz"; ls "$assets"/"$name".part* 2>/dev/null || true; } |
		while IFS= read -r file; do
			[ -f "$file" ] || continue
			basename "$file"
		done
}

tar -czf "$work/bootstrap.tar.gz" -C "$prefix" .
tar -czf "$work/reh-web.tar.gz" -C "$reh_dir" .

{
	echo "bundle.version=bootstrap-$bootstrap_run-$bootstrap_id-reh-$reh_run-$reh_id"
	for name in bootstrap reh-web; do
		parts="$(stage_payload "$name" "$work/$name.tar.gz")"
		: >"$work/$name.joined"
		for part in $parts; do cat "$assets/$part" >>"$work/$name.joined"; done
		echo "payload.$name.sha256=$(sha256sum "$work/$name.joined" | cut -d' ' -f1)"
		echo "payload.$name.size=$(stat -c %s "$work/$name.joined")"
		i=0
		for part in $parts; do
			echo "payload.$name.part.$i=$part"
			i=$((i + 1))
		done
	done
} >"$assets/bundle-manifest.properties"

note "manifest:"
sed 's/^/  /' "$assets/bundle-manifest.properties" >&2
ls -la "$assets" | sed 's/^/stage-apk-payload: /' >&2
rm -rf "$work"
