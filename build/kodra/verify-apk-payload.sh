#!/usr/bin/env bash
# Verify that an APK really carries the payload the manifest describes.
#
# Everything is read back *from the APK*, not from the assets directory: the staging step
# having written a file is not evidence that AAPT2 packed it. The parts of each payload are
# extracted in manifest order, joined, and compared with the manifest's length and digest —
# the same two checks the installer performs on the device before it extracts anything.
#
# Usage: verify-apk-payload.sh <apk> <assets-dir>
# Env:   GITHUB_STEP_SUMMARY  appended to when set
set -euo pipefail

apk="${1:?usage: verify-apk-payload.sh <apk> <assets-dir>}"
assets="${2:?usage: verify-apk-payload.sh <apk> <assets-dir>}"
manifest="$assets/bundle-manifest.properties"
work="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/apk-payload"

summarize() { [ -n "${GITHUB_STEP_SUMMARY:-}" ] && printf '%s\n' "$*" >>"$GITHUB_STEP_SUMMARY"; return 0; }

[ -f "$apk" ] || { echo "::error title=APK payload::no APK at $apk"; exit 1; }
[ -f "$manifest" ] || { echo "::error title=APK payload::no manifest at $manifest"; exit 1; }

echo "apk: $apk ($(stat -c %s "$apk") bytes)"
summarize "APK: $(basename "$apk"), $(stat -c %s "$apk") bytes"

# What the payload looks like on disk and what the APK actually contains. These listings are
# the evidence for every "the file is there but the APK is empty" report.
echo "::notice title=payload-on-disk::$(ls -l "$assets" | tr '\n' ';' | cut -c1-900)"
echo "::notice title=apk-size::$(stat -c %s "$apk") bytes"
echo "::notice title=apk-assets::$(unzip -l "$apk" | awk '$4 ~ /^assets\// {printf "%s(%s) ", $4, $1}' | cut -c1-900)"
merged="$(dirname "$assets")/../../build/intermediates/assets"
echo "::notice title=merged-assets::$(ls -l "$merged"/*/ 2>/dev/null | tr '\n' ';' | cut -c1-900)"

rm -rf "$work" && mkdir -p "$work"
unzip -q -o "$apk" 'assets/*' -d "$work"

for payload in bootstrap reh-web; do
	want_sha="$(grep "^payload.$payload.sha256=" "$manifest" | cut -d= -f2)"
	want_size="$(grep "^payload.$payload.size=" "$manifest" | cut -d= -f2)"
	parts="$(grep "^payload.$payload.part." "$manifest" | sort -t. -k4,4n | cut -d= -f2)"
	[ -n "$parts" ] || { echo "::error title=APK payload::$payload lists no parts"; exit 1; }
	: >"$work/$payload.joined"
	for part in $parts; do
		src="$work/assets/$part"
		if [ ! -f "$src" ]; then
			echo "::error title=APK payload::$part is not in the APK"
			echo "entries present:" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
			ls -la "$work/assets" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
			exit 1
		fi
		cat "$src" >>"$work/$payload.joined"
	done
	got_size="$(stat -c %s "$work/$payload.joined")"
	got_sha="$(sha256sum "$work/$payload.joined" | cut -d' ' -f1)"
	if [ "$got_size" != "$want_size" ]; then
		echo "::error title=APK payload::$payload is $got_size bytes, manifest says $want_size"
		exit 1
	fi
	if [ "$got_sha" != "$want_sha" ]; then
		echo "::error title=APK payload::$payload sha256 is $got_sha, manifest says $want_sha"
		exit 1
	fi
	echo "$payload: $got_size bytes over $(printf '%s\n' "$parts" | wc -l) part(s), digest matches"
	summarize "$payload: $got_size bytes, digest matches"
done

# The settings the workbench has to load *unchanged*: the file in the APK must be the
# repository's own sample, byte for byte, not a rewritten copy.
sample="${3:-docs/sample-settings.json}"
if [ -f "$sample" ]; then
	want="$(sha256sum "$sample" | cut -d' ' -f1)"
	got="$(sha256sum "$work/assets/settings.json" 2>/dev/null | cut -d' ' -f1)"
	if [ "$got" != "$want" ]; then
		echo "::error title=APK payload::settings.json in the APK ($got) is not $sample ($want)"
		exit 1
	fi
	echo "settings.json: identical to $sample"
fi

# The payload's digest proves the parts are the ones CI packed, not what CI packed. The
# extension directories are the part a staging mistake would silently drop — the digest would
# still match, because it is computed from the same tree. So the reassembled server archive is
# listed and every pinned extension must be inside it.
pins="${4:-kodra/extensions/pinned.json}"
if [ -f "$pins" ]; then
	listing="$work/reh-listing.txt"
	tar -tzf "$work/reh-web.joined" >"$listing" || {
		echo "::error title=APK payload::the server archive is not a readable tar.gz"
		exit 1
	}
	missing=""
	for id in $(python3 -c 'import json,sys;print("\n".join(e["id"] for e in json.load(open(sys.argv[1]))["extensions"]))' "$pins") \
		$(ls kodra/extensions 2>/dev/null | grep -v -e pinned.json -e test); do
		grep -qE "^\./extensions/$id/package\.json$" "$listing" || missing="$missing $id"
	done
	if [ -n "$missing" ]; then
		echo "::error title=APK payload::the server archive is missing extensions:$missing"
		exit 1
	fi
	echo "extensions in the server archive: $(grep -cE '^\./extensions/[^/]+/package\.json$' "$listing")"
	summarize "extensions in the server archive: $(grep -cE '^\./extensions/[^/]+/package\.json$' "$listing")"
	# The upstream provider must not be there: it registers the same `github` id as ours.
	if grep -qE '^\./extensions/github-authentication/' "$listing"; then
		echo "::error title=APK payload::the upstream github-authentication extension is still in the payload"
		exit 1
	fi
fi

# The two extension manifests are small enough to check by name.
for expected in settings.json extensions-manifest.properties bundle-manifest.properties; do
	[ -f "$work/assets/$expected" ] || {
		echo "::error title=APK payload::assets/$expected is not in the APK"
		exit 1
	}
done
echo "settings and manifests: present"
