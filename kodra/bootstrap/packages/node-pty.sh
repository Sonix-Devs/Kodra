# node-pty — the PTY layer behind the integrated terminal.
#
# remote/package.json pins ^1.2.0-beta.18, so that exact release is compiled
# here. Every prebuild npm would otherwise pick is glibc or musl and cannot load
# on bionic, which is why nothing is downloaded precompiled.
#
# The addon is built against the Node tree that was just installed into the
# prefix (--nodedir), not against a downloaded header tarball: the ABI number and
# the V8 headers have to be the ones the shipped node actually exports.
PKG_VERSION=1.2.0-beta.18
PKG_URL="https://registry.npmjs.org/node-pty/-/node-pty-$PKG_VERSION.tgz"
# dist.integrity from the npm registry packument for this exact version.
PKG_SHA512="3Rej3788OnasAwoSmTZhlCeUraJ9CQldtL5b571b9+3Nv47+PaxA5VPIGOOs+16OYQePTrC1Lrs8a9/df5WPRg=="

# What this package must leave in the prefix; build.sh fails the build if any of it
# is missing, so a wrong DESTDIR cannot pass as success.
PKG_ARTIFACTS="lib/node_modules/node-pty/build/Release/pty.node"

build() {
	local archive src nodedir dest
	archive="$(pkg_fetch_sha512 "$PKG_URL" "$PKG_SHA512")" || return 1
	pkg_extract "$archive" "$PKG_DIR" >/dev/null || return 1
	src="$PKG_DIR/package"
	# node-pty asks for -lutil on every non-Windows, non-mac platform, and bionic has no
	# libutil at all: openpty/forkpty live in libc there. The entry can never resolve, so
	# it is removed before gyp reads the file. Anchored on the one line that holds it.
	if grep -q "'-lutil'" "$src/binding.gyp"; then
		python3 - "$src/binding.gyp" <<'KODRA_PTY_GYP' || return 1
import re
import sys

path = sys.argv[1]
with open(path, encoding="utf-8") as handle:
    text = handle.read()
patched, count = re.subn(r"^[ \t]*'-lutil'\n", "", text, count=1, flags=re.M)
if count != 1:
    sys.exit("expected one -lutil entry in binding.gyp, removed %d" % count)
with open(path, "w", encoding="utf-8") as handle:
    handle.write(patched)
KODRA_PTY_GYP
		ci_notice "node-pty" "dropped -lutil from binding.gyp: bionic keeps pty helpers in libc"
	fi
	# node-pty 1.2.0-beta.18 declares devEngines demanding node>=24 and npm>=11.6.3 with
	# onFail:error, and npm enforces that for the package it is installing into — the
	# build host's node and npm only need to be new enough to run node-gyp, and the ABI
	# that matters comes from the headers. Dropping the field is what lets npm run at
	# all; every other key is preserved.
	python3 - "$src/package.json" <<'KODRA_PTY_PKG' || return 1
import json
import sys

path = sys.argv[1]
with open(path, encoding="utf-8") as handle:
    manifest = json.load(handle)
if manifest.pop("devEngines", None) is not None:
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(manifest, handle, indent=2)
        handle.write("\n")
KODRA_PTY_PKG
	ci_notice "node-pty" "removed devEngines from package.json so npm accepts the build host"
	# The node recipe extracts into $BUILD_ROOT/src/node-<version>, which leaves the
	# tarball's own top-level directory inside it; accept either shape rather than
	# encoding one of them here.
	nodedir=""
	local candidate
	for candidate in "$BUILD_ROOT/src/node-$NODE_VERSION/node-v$NODE_VERSION" \
		"$BUILD_ROOT/src/node-$NODE_VERSION"; do
		if [ -f "$candidate/common.gypi" ]; then
			nodedir="$candidate"
			break
		fi
	done
	if [ -z "$nodedir" ]; then
		ci_error "node-pty" "no Node source tree with common.gypi under $BUILD_ROOT/src/node-$NODE_VERSION (build node first)"
		return 1
	fi

	# node-gyp compiles an addon against <nodedir>/include/node, which a source
	# checkout does not contain — `make install` creates it, and the node recipe has
	# just installed into the prefix. Copying it back is what makes the tree a valid
	# --nodedir; without it node-gyp falls back to downloading headers for whatever
	# node runs the build, and the addon would then be built against the wrong ABI.
	if [ ! -f "$nodedir/include/node/node_version.h" ]; then
		if [ ! -d "$KODRA_ROOTFS$KODRA_PREFIX/include/node" ]; then
			ci_error "node-pty" "no installed headers at $KODRA_ROOTFS$KODRA_PREFIX/include/node"
			return 1
		fi
		mkdir -p "$nodedir/include/node"
		cp -a "$KODRA_ROOTFS$KODRA_PREFIX/include/node/." "$nodedir/include/node/" || return 1
		ci_notice "node-pty" "copied installed headers into $nodedir/include/node"
	fi

	# pty.cc includes <pty.h> and calls forkpty(3). Probe rather than assume: if bionic
	# provides both, nothing is patched. If it does not, the Kodra header is installed as
	# <pty.h> in a private include directory — force-including it alone would not help,
	# because the #include <pty.h> in pty.cc still has to resolve.
	shim_flags=""
	if printf '#include <pty.h>\nint main(void){return forkpty(0,0,0,0);}\n' |
		"$CC" $ANDROID_CFLAGS -x c - -o /dev/null $ANDROID_LDFLAGS 2>/dev/null; then
		ci_notice "node-pty" "bionic provides pty.h and forkpty(3); building unpatched"
	else
		mkdir -p "$PKG_DIR/shim" || return 1
		cp "$here/patches/node-pty-android.h" "$PKG_DIR/shim/pty.h" || return 1
		shim_flags="-I$PKG_DIR/shim"
		ci_notice "node-pty" "bionic lacks forkpty(3); using the Kodra <pty.h>"
	fi

	cd "$src" || return 1
	# --ignore-scripts: node-pty's install hook downloads prebuilds, which is exactly
	# what must not happen here.
	npm install --ignore-scripts --omit=dev --no-audit --no-fund >npm-install.log 2>&1 || {
		cat npm-install.log
		return 1
	}
	# Pin the build tool instead of relying on whatever node-gyp npm happens to bundle.
	npm install --no-save --ignore-scripts --no-audit --no-fund node-gyp@10 >npm-gyp.log 2>&1 || {
		cat npm-gyp.log
		return 1
	}

	# The addon is a shared object: it must not request a program interpreter, so the
	# loader flag in the toolchain's link flags is dropped rather than inherited.
	# Two of the addon's flags come from the node tree rather than from here. node-gyp
	# includes <nodedir>/common.gypi, and that file reads the OS from the *target's*
	# config.gypi — which says 'android' — so its Android branch applies: it dereferences
	# android_ndk_path, which is undefined unless it is passed as a variable exactly as
	# the node build passes it, and it puts -fno-exceptions in cflags_cc. node-pty
	# depends on node-addon-api's *_except target, which defines NAPI_CPP_EXCEPTIONS and
	# compiles throw/catch, so exceptions are re-enabled after it; env CXXFLAGS are
	# appended after gyp's own flags, so -fexceptions wins.
	local pty_ldflags
	pty_ldflags="$(printf '%s' "$ANDROID_LDFLAGS" | sed 's|-Wl,--dynamic-linker=[^ ]*||')"

	CC="$CC" CXX="$CXX" AR="$AR" \
		CFLAGS="$ANDROID_CFLAGS -O2 $shim_flags" \
		CXXFLAGS="$ANDROID_CFLAGS -O2 -fno-rtti -fexceptions $shim_flags" \
		LDFLAGS="$pty_ldflags -L$KODRA_PREFIX/lib" \
		./node_modules/.bin/node-gyp rebuild \
		--nodedir="$nodedir" \
		--arch=arm64 \
		--android_ndk_path="$ANDROID_NDK_ROOT" \
		--release >node-gyp.log 2>&1 || {
		_node_pty_report node-gyp.log
		return 1
	}

	# Runtime layout only: no prebuilds for other platforms, no build byproducts.
	dest="$KODRA_ROOTFS$KODRA_PREFIX/lib/node_modules/node-pty"
	mkdir -p "$dest/build/Release"
	cp -a lib package.json "$dest/"
	cp build/Release/pty.node "$dest/build/Release/pty.node" || return 1
	ensure_shared_runtime "$dest/build/Release/pty.node" || return 1
	ci_notice "node-pty" "installed $(file -b "$dest/build/Release/pty.node")"
}

# _node_pty_report <log> — job logs are not readable from the environment this port is
# developed in, so a failure has to explain itself through annotations. node-gyp ends
# its output with its own bookkeeping, which says nothing about the cause; the cause is
# a gyp complaint, a node-gyp stack message, or a compiler/linker line, so those are
# what get emitted, as ::error commands that the driver relays verbatim.
_node_pty_report() {
	local log="$1" line n=0
	[ -s "$log" ] || {
		ci_error "node-pty" "node-gyp produced no output at all"
		return 0
	}
	ci_error "node-pty" "node-gyp failed; $(wc -l <"$log" | tr -d ' ') lines of output"
	for line in "$(grep -a -m1 'gyp info spawn \S*gyp' "$log" || true)"; do
		[ -n "$line" ] && ci_error "node-pty" "gyp command: ${line:0:300}"
	done
	while IFS= read -r line; do
		ci_error "node-pty" "${line:0:300}"
		n=$((n + 1))
		if [ "$n" -ge 12 ]; then
			break
		fi
	done < <(grep -aE '^gyp: |^gyp ERR! stack|error:|fatal error|undefined reference|cannot find|No such file|^make.*Error' "$log")
	return 0
}
