#!/usr/bin/env bash
# Fetch the pinned third-party extensions into a directory that the payload then carries.
#
# There is no Marketplace here and there never will be: every extension is named by its
# GitHub repository, a pinned tag and the release asset that tag published. A vsix from a
# GitHub release is a platform-independent zip — the extension's own JavaScript plus its
# dependencies and any native binaries it happens to ship — so the same file works in the
# REH tree on the device.
#
# What this script refuses to do:
#   * install anything whose package.json license does not match the pin
#   * unpack outside the target directory
#   * accept an asset whose digest changes while the pin is fixed
#
# Usage: fetch-extensions.sh <out-dir> [pinned.json]
# Env:   KODRA_EXTENSIONS_OFFLINE=<dir of already downloaded vsix files> skips the network
#        GH_TOKEN  passed to gh/curl for a private repository, if one is ever needed.
set -euo pipefail

out="${1:?usage: fetch-extensions.sh <out-dir> [pinned.json]}"
pins="${2:-$(cd "$(dirname "$0")/../.." && pwd)/kodra/extensions/pinned.json}"
work="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/kodra-extensions"

mkdir -p "$out" "$work"
: >"$work/manifest.properties"

note() { printf '%s\n' "$*" >&2; }
# Annotations for the same reason as in the payload staging: the job log is not readable
# from where this port is developed, but annotations are.
annotate() { printf '::notice title=extensions::%s\n' "$*"; }
fail() {
	printf '::error title=extensions::%s\n' "$*"
	exit 1
}

[ -f "$pins" ] || fail "no pin file at $pins"

# One record per line, so bash never needs a JSON parser. A source build has no asset and
# carries its build commands and the files worth keeping. The separator is a unit separator
# and not a tab: IFS treats a tab as whitespace, so `read` would collapse the empty fields a
# source build has, shifting every value one column to the left.
python3 - "$pins" <<'PY' >"$work/pins.txt"
import json, sys
doc = json.load(open(sys.argv[1]))
for e in doc["extensions"]:
    build = e.get("build")
    print("\x1f".join([
        e["id"], e["repo"], e["tag"], e.get("asset", ""), e.get("license", ""), e.get("sha256", ""),
        e.get("source") or e.get("asset") or "",
        "|".join(build["commands"]) if build else "",
        ",".join(build.get("keep", [])) if build else "",
    ]))
PY

count=0
while IFS=$'\x1f' read -r id repo tag asset license want_sha source_file build_commands keep; do
	[ -n "$id" ] || continue
	count=$((count + 1))

	# --- source build: a pinned tag with no release asset -------------------------------
	# Nothing from the Marketplace, and nothing from a release that does not exist: the
	# tag's own tree is fetched, built with the scripts it declares, and the result is the
	# extension directory. `keep` names what survives, so a 200 MB checkout of sources does
	# not end up in the payload.
	if [ -n "$build_commands" ]; then
		tarball="$work/$id.tar.gz"
		if [ ! -f "$tarball" ]; then
			curl -fsSL --retry 3 --retry-delay 2 -o "$tarball.part" \
				"https://codeload.github.com/$repo/tar.gz/$tag" || fail "$id: could not fetch $repo@$tag"
			mv "$tarball.part" "$tarball"
		fi
		got_sha="$(sha256sum "$tarball" | cut -d' ' -f1)"
		if [ -n "$want_sha" ]; then
			[ "$got_sha" = "$want_sha" ] || fail "$id: source tarball sha256 is $got_sha, pinned $want_sha"
		else
			annotate "unpinned digest for $id $tag source: $got_sha — add it to kodra/extensions/pinned.json"
		fi

		tree="$work/tree-$count"
		rm -rf "$tree" && mkdir -p "$tree"
		tar -xzf "$tarball" -C "$tree" --strip-components=1 || fail "$id: tarball is not readable"
		declared="$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1])).get("license",""))' "$tree/package.json")"
		[ -n "$declared" ] || fail "$id: package.json declares no license"
		case "${declared,,}" in "${license,,}") ;; *) fail "$id: declares '$declared', pinned '$license'" ;; esac

		pushd "$tree" >/dev/null
		if [ -f package-lock.json ]; then
			npm ci --no-audit --no-fund --loglevel=error || fail "$id: npm ci failed"
		else
			npm install --no-audit --no-fund --loglevel=error || fail "$id: npm install failed"
		fi
		# Split on newlines, not on spaces: a build command is a shell command line
		# (`npm run vscode:prepublish`), and word splitting would turn it into three.
		while IFS= read -r command; do
			[ -n "$command" ] || continue
			note "$id: $command"
			eval "$command" || fail "$id: '$command' failed"
			# The trailing newline matters: `read` reports EOF for a last line without one and
			# the loop skips that line entirely — which silently skipped the only command.
		done < <(printf '%s\n' "$build_commands" | tr '|' '\n')
		npm prune --omit=dev --no-audit --no-fund --loglevel=error || true
		popd >/dev/null

		target="$out/$id"
		rm -rf "$target" && mkdir -p "$target"
		# keep is a comma-separated list of globs, relative to the built tree.
		IFS=',' read -r -a globs <<<"$keep"
		for glob in "${globs[@]}"; do
			[ -n "$glob" ] || continue
			# shellcheck disable=SC2086
			for item in "$tree"/$glob; do
				[ -e "$item" ] || continue
				cp -a "$item" "$target/"
			done
		done
		# The entry point must exist after the build, or the extension would fail to load on
		# the device with nothing in the log to say why.
		main="$(python3 -c 'import json,sys;d=json.load(open(sys.argv[1]));print(d.get("main") or d.get("browser") or "")' "$target/package.json")"
		entry="${main#./}"
		entry="${entry%.js}"
		[ -n "$main" ] || fail "$id: package.json declares no entry point"
		{ [ -f "$target/$entry.js" ] || [ -f "$target/$entry" ]; } ||
			fail "$id: built tree has no $main"
		rm -f "$tarball"

		{
			echo "extension.$count.id=$id"
			echo "extension.$count.version=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["version"])' "$target/package.json")"
			echo "extension.$count.repo=$repo"
			echo "extension.$count.tag=$tag"
			echo "extension.$count.asset=(source)"
			echo "extension.$count.sha256=$got_sha"
			echo "extension.$count.size=$(du -sb "$target" | cut -f1)"
			echo "extension.$count.license=$declared"
		} >>"$work/manifest.properties"
		annotate "$id built from $repo@$tag ($declared), entry $main"
		continue
	fi

	vsix="$work/$asset"
	if [ ! -f "$vsix" ]; then
		if [ -n "${KODRA_EXTENSIONS_OFFLINE:-}" ] && [ -f "$KODRA_EXTENSIONS_OFFLINE/$asset" ]; then
			cp "$KODRA_EXTENSIONS_OFFLINE/$asset" "$vsix"
		else
			url="https://github.com/$repo/releases/download/$tag/$asset"
			note "downloading $id $tag"
			# -f: a 404 must fail loudly; a redirect to a CDN is expected and followed.
			curl -fsSL --retry 3 --retry-delay 2 -o "$vsix.part" "$url" ||
				fail "$id: could not download $url"
			mv "$vsix.part" "$vsix"
		fi
	fi

	got_sha="$(sha256sum "$vsix" | cut -d' ' -f1)"
	got_size="$(stat -c %s "$vsix")"
	if [ -n "$want_sha" ]; then
		[ "$got_sha" = "$want_sha" ] ||
			fail "$id: $asset sha256 is $got_sha, pinned $want_sha"
	else
		annotate "unpinned digest for $id $tag: $got_sha ($got_size bytes) — add it to kodra/extensions/pinned.json"
	fi

	stage="$work/unpack-$count"
	rm -rf "$stage" && mkdir -p "$stage"
	unzip -q "$vsix" -d "$stage" || fail "$id: $asset is not a readable vsix"
	# A vsix keeps the extension under extension/. Anything else would land files in the
	# extensions directory root, so it is refused rather than guessed at.
	[ -f "$stage/extension/package.json" ] || fail "$id: vsix has no extension/package.json"

	declared="$(python3 - "$stage/extension/package.json" <<'PY'
import json, sys
print(json.load(open(sys.argv[1])).get("license", ""))
PY
)"
	[ -n "$declared" ] || fail "$id: package.json declares no license"
	case "${declared,,}" in
		"${license,,}") ;;
		*) fail "$id: declares license '$declared', pinned '$license'" ;;
	esac

	target="$out/$id"
	rm -rf "$target"
	mkdir -p "$target"
	cp -a "$stage/extension/." "$target/"
	# The license text must travel with the code; a missing one is a distribution problem.
	if ! ls "$target"/LICENSE* "$target"/license* >/dev/null 2>&1; then
		note "warning: $id ships no LICENSE file (package.json says $declared)"
	fi

	{
		echo "extension.$count.id=$id"
		echo "extension.$count.version=$(python3 - "$target/package.json" <<'PY'
import json, sys
print(json.load(open(sys.argv[1])).get("version", ""))
PY
)"
		echo "extension.$count.repo=$repo"
		echo "extension.$count.tag=$tag"
		echo "extension.$count.asset=$asset"
		echo "extension.$count.sha256=$got_sha"
		echo "extension.$count.size=$got_size"
		echo "extension.$count.license=$declared"
	} >>"$work/manifest.properties"
	annotate "$id $(python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['version'])" "$target/package.json") ($declared) from $repo@$tag"
done <"$work/pins.txt"

[ "$count" -gt 0 ] || fail "no extensions are pinned"
cp "$work/manifest.properties" "$out/extensions-manifest.properties"
note "extensions manifest:"
sed 's/^/  /' "$out/extensions-manifest.properties" >&2
note "$count extension(s) in $out"
