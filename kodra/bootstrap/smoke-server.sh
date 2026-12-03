#!/usr/bin/env bash
# Runtime smoke inside the Android userland: start the unpacked server with the bionic
# node, talk to it over loopback with the connection token, and run commands through a
# real PTY — the same path the integrated terminal uses.
#
# Everything here is what a desktop CI cannot check: bionic's linker resolving the REH
# server's dependencies, the node-pty addon loading inside Android, and git executing
# under the same environment the app gives it.
#
# Usage: smoke-server.sh <prefix> <reh-package-dir> <workspace>
# Called from the bootstrap workflow via android-runtime.sh (chroot), so the paths are
# device paths and `node` is the prefix's bionic build.
set -euo pipefail

prefix="${1:?prefix}"
reh="${2:?reh package}"
work="${3:?workspace}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$here/lib/ci.sh" 2>/dev/null || true

node="$prefix/bin/node"
main="$reh/out/server-main.js"
token_file="$work/token"
server_log="$work/server.log"
mkdir -p "$work/home" "$work/user-data" "$work/extensions"
# Ask node whether it runs; do not ask the filesystem whether it looks runnable. A chroot
# listing showed `-rwxr-xr-x` and 56 MB for this exact path while `test -x` said no — mode
# bits, the bind mount and root's access rules disagree in ways that cannot be settled by
# inspection. An execution is the question the app actually asks, and it fails with an errno
# or a linker message that names the real cause.
node_version=""
if [ -f "$node" ]; then
	if node_version="$("$node" --version 2>&1)"; then
		ci_notice "smoke-server" "node runs: $(printf '%s' "$node_version" | head -n1)"
	else
		rc=$?
		ci_error "smoke-server" "the prefix's node could not run (rc=$rc): $(printf '%s' "$node_version" | tr '\n' ' ' | cut -c1-300)"
		ci_notice "smoke-server" "stat: $(stat -c '%A %U %G %s' "$node" 2>&1 | cut -c1-120)"
		ci_notice "smoke-server" "prefix/bin: $(ls -A "$prefix/bin" 2>&1 | tr '\n' ' ' | cut -c1-400)"
		ci_notice "smoke-server" "whoami=$(id -u 2>/dev/null || echo '?') uname=$(uname -m 2>/dev/null || echo '?') libs=$(ls "$prefix/lib" 2>&1 | tr '\n' ' ' | cut -c1-200)"
		exit 1
	fi
else
	ci_error "smoke-server" "no bionic node at $node"
	ci_notice "smoke-server" "prefix listing: $(ls -la "$prefix" 2>&1 | tr '\n' ' ' | cut -c1-400)"
	ci_notice "smoke-server" "prefix/bin: $(ls -A "$prefix/bin" 2>&1 | tr '\n' ' ' | cut -c1-400)"
	ci_notice "smoke-server" "whoami=$(id -u 2>/dev/null || echo '?') uname=$(uname -m 2>/dev/null || echo '?')"
	exit 1
fi
[ -f "$main" ] || { ci_error "smoke-server" "no server entry point at $main"; exit 1; }

# The capability that decides whether this server can start at all: a V8 with ICU compiles
# a Unicode property escape, one without ICU throws "Invalid property name in character
# class", and the server's module loader uses such a regex on its first file URL. Node
# 24.22.1 built with --with-intl=none dies there in milliseconds and says nothing, so the
# check is a separate, named section rather than a footnote in the server's output.
if ! "$node" -e 'new RegExp("[\\p{L}]", "u"); if (typeof Intl !== "object") process.exit(2)' 2>/dev/null; then
	ci_error "smoke-server" "node has no ICU: Unicode property escapes (\\p{L}) and Intl are unavailable, and the server cannot start without them"
	ci_notice "smoke-server" "rebuild node with --with-intl=small-icu (kodra/bootstrap/packages/node.sh)"
	exit 1
fi
ci_notice "smoke-server" "node supports Unicode property escapes and Intl"

printf '%s' "${KODRA_TOKEN:-$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')}" >"$token_file"
chmod 600 "$token_file"

export HOME="$work/home" PREFIX="$prefix" TMPDIR="$prefix/tmp"
export LD_LIBRARY_PATH="$prefix/lib"
export PATH="$prefix/bin:/system/bin:/system/xbin"
export NODE_PATH="$prefix/lib/node_modules"
export TERM=xterm-256color

server_pid=""
cleanup() {
	[ -n "$server_pid" ] && kill "$server_pid" 2>/dev/null || true
	[ -n "$server_pid" ] && wait "$server_pid" 2>/dev/null || true
}
trap cleanup EXIT

# --- 1. the server starts at all, under bionic ------------------------------
# Two flag sets are tried: the full one first, then only the flags the server is known to
# accept. The first attempt died with nothing but bionic linker warnings in its log, which
# cannot distinguish "an argument it rejects" from "a crash before the first line", so the
# second attempt is the experiment and the log decides.
start_server() {
	local log="$1" mode="$2"
	shift 2
	# --log trace is the server's own idea of what it is doing: the silent exit has produced
	# nothing but bionic linker warnings, and the trace is the only account available.
	# The preload writes console output synchronously and reports the exit stack: without it a
	# server that calls process.exit() leaves nothing but the linker's own warnings in the log,
	# because console output on a pipe is asynchronous and is dropped when the process ends.
	local -a command=("$node" "$main")
	if [ "$mode" = "--launcher" ]; then
		# The packaged launcher is a POSIX shell script with a shebang Android cannot honour.
		command=("$prefix/bin/bash" "$1")
		shift
	fi
	NODE_OPTIONS="--require $prefix/opt/smoke/lib/preload-exit.cjs" \
		VSCODE_LOGS="$(dirname "$log")/vscode-logs" \
		"${command[@]}" "$@" >"$log" 2>&1 &
	server_pid=$!
}

wait_for_port() {
	local log="$1" port=""
	for _ in $(seq 1 120); do
		port="$(grep -oE '127\.0\.0\.1:[0-9]+' "$log" | head -n1 | grep -oE '[0-9]+$' || true)"
		[ -n "$port" ] && { echo "$port"; return 0; }
		if ! kill -0 "$server_pid" 2>/dev/null; then
			return 1
		fi
		sleep 1
	done
	return 2
}

# The invocation CI drives against the packaged server on a native ARM64 runner
# (build/kodra/smokeTestPackagedServer.ts) is the only one known to bind: it includes
# --server-data-dir, --disable-telemetry and --accept-server-license-terms. The first
# device builds passed none of them and the server exited before logging anything, so the
# smoke reproduces the app's invocation exactly, launcher first and server-main.js second.
server_data="$work/server-data"
mkdir -p "$server_data" "$work/user-data" "$work/extensions"
flags=(--host 127.0.0.1 --port 0 --connection-token-file "$token_file" \
	--server-data-dir "$server_data" --user-data-dir "$work/user-data" \
	--extensions-dir "$work/extensions" --disable-telemetry --accept-server-license-terms --log trace)

launcher="$(ls "$reh"/bin/* 2>/dev/null | grep -v '/node$' | head -n1 || true)"

port=""
if [ -n "$launcher" ]; then
	ci_notice "smoke-server" "launcher: ${launcher#"$prefix"/}"
	start_server "$server_log" --launcher "$launcher" "${flags[@]}"
	port="$(wait_for_port "$server_log")" || port=""
	[ -n "$port" ] && ci_notice "smoke-server" "the launcher bound the port"
fi
if [ -z "$port" ]; then
	# A process that never bound must not stay around while the second attempt runs.
	[ -n "$server_pid" ] && kill "$server_pid" 2>/dev/null || true
	ci_notice "smoke-server" "launcher attempt: $(tail -n 15 "$server_log" 2>/dev/null | tr '\n' ' ' | cut -c1-500)"
	start_server "$server_log.direct" --direct "${flags[@]}"
	if ! port="$(wait_for_port "$server_log.direct")"; then
		rc=$?
		ci_error "smoke-server" "the server exited before binding ($rc): $(tail -n 25 "$server_log.direct" | tr '\n' ' ' | cut -c1-900)"
		ci_notice "smoke-server" "preload present: $(test -f "$prefix/opt/smoke/lib/preload-exit.cjs" && echo yes || echo no); log dir: $(find "$work/user-data/logs" -type f 2>/dev/null | head -3 | tr '\n' ' ')"
		exit 1
	fi
fi
ci_notice "smoke-server" "server bound on 127.0.0.1:$port"

# --- 2. the workbench is served, and the token is enforced ------------------
# A node client rather than curl: the prefix has no curl, and using the same runtime keeps
# this honest about what the device can do. The server answers `/?tkn=…` with a redirect and
# a cookie rather than the page, so the client follows it — a status-only check called that
# a failure and, with `set -e`, ended the section without saying so.
http_probe() {
	"$node" - "$@" <<'NODE'
const http = require('http');
const [port, token] = process.argv.slice(2);

function request(path, cookie) {
	return new Promise((resolve) => {
		const headers = cookie ? { cookie } : {};
		const req = http.get({ host: '127.0.0.1', port: Number(port), path, headers }, (res) => {
			let body = '';
			res.on('data', (d) => (body += d));
			res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body }));
		});
		req.on('error', (e) => resolve({ status: 0, headers: {}, body: `error ${e.message}` }));
	});
}

(async () => {
	const denied = await request('/');
	console.log(`without the token: ${denied.status} ${denied.body.length} bytes`);

	let res = await request(token ? `/?tkn=${encodeURIComponent(token)}` : '/');
	let cookie = (res.headers['set-cookie'] || []).map((c) => c.split(';')[0]).join('; ');
	if (res.status >= 300 && res.status < 400 && res.headers.location) {
		res = await request(res.headers.location, cookie);
	}
	const served = res.status === 200 && /workbench/i.test(res.body);
	console.log(`with the token: ${res.status} ${res.body.length} bytes cookie=${cookie ? 'yes' : 'no'} page=${served ? 'workbench' : 'no-workbench'}`);
	if (denied.status === 200) process.exit(3);
	if (!served) process.exit(2);
})();
NODE
}

probe=""
probe="$(http_probe "$port" "$(cat "$token_file")")" || rc=$?
rc=${rc:-0}
[ -n "$probe" ] && ci_notice "smoke-server" "$(printf '%s' "$probe" | tr '\n' ' / ')"
if [ "$rc" -ne 0 ]; then
	ci_error "smoke-server" "the workbench was not served with the token (probe exit $rc): $(printf '%s' "$probe" | tr '\n' ' / ')"
	ci_notice "smoke-server" "server log tail: $(tail -n 12 "$server_log" 2>/dev/null | tr '\n' ' ' | cut -c1-400)"
	exit 1
fi

# --- 3. a real PTY, a real shell, real programs -----------------------------
pty_rc=0
"$node" - "$prefix" "$work" <<'NODE' || pty_rc=$?
const path = require('path');
const [prefix, work] = process.argv.slice(2);
const pty = require(path.join(prefix, 'lib/node_modules/node-pty'));
const shell = path.join(prefix, 'bin/bash');
const term = pty.spawn(shell, ['-lc', [
  'echo PTY_OK',
  'git --version',
  'mkdir -p ' + work + '/repo && cd ' + work + '/repo',
  'git init -q . && git -c user.email=k@kodra.invalid -c user.name=Kodra commit -q --allow-empty -m smoke',
  'git log --format=%s -1',
  'echo DONE',
].join('; ')], {
  name: 'xterm-256color', cols: 100, rows: 30, cwd: work,
  env: { ...process.env, TERM: 'xterm-256color' },
});
let out = '';
const timer = setTimeout(() => { console.log(out); console.log('TIMEOUT'); process.exit(5); }, 120000);
term.onData((d) => {
  out += d;
  if (out.includes('DONE')) {
    clearTimeout(timer);
    console.log(out.split('\n').filter((l) => l.trim()).slice(-8).join('\n'));
    term.kill();
    const ok = out.includes('PTY_OK') && /git version 2\.\d+/.test(out) && out.includes('smoke');
    process.exit(ok ? 0 : 6);
  }
});
NODE
if [ "$pty_rc" -ne 0 ]; then
	ci_error "smoke-server" "PTY/git check failed with $pty_rc"
	exit 1
fi
ci_notice "smoke-server" "PTY, bash, git init/commit/log all ran inside the Android userland"

# --- 4. clone over a local path (no network in the chroot) ------------------
clone_rc=0
"$node" - "$prefix" "$work" <<'NODE' || clone_rc=$?
const path = require('path');
const { execFileSync } = require('child_process');
const [prefix, work] = process.argv.slice(2);
const git = path.join(prefix, 'bin/git');
const env = { ...process.env };
execFileSync(git, ['clone', '-q', path.join(work, 'repo'), path.join(work, 'clone')], { env, stdio: 'inherit' });
const log = execFileSync(git, ['-C', path.join(work, 'clone'), 'log', '--format=%s', '-1'], { env }).toString().trim();
console.log('cloned commit:', log);
if (log !== 'smoke') process.exit(7);
NODE
if [ "$clone_rc" -ne 0 ]; then
	ci_error "smoke-server" "git clone of a local repository failed with $clone_rc"
	exit 1
fi
ci_notice "smoke-server" "git clone of a local repository works"

# --- 5. the workspace: a file written by a shell, read back through the server ------
# "Open a folder and save a file" cannot be driven from a headless runner without a
# browser, but the part that can fail on a device can be: the *server process* reads a
# workspace path through its own file service, with the same connection token the WebView
# uses. A path it cannot read is a folder it cannot open, whatever the UI does.
file="$work/hello.txt"
printf 'kodra-smoke\n' >"$file"
read_rc=0
"$node" - "$port" "$(cat "$token_file")" "$file" <<'NODE' || read_rc=$?
const http = require('http');
const [port, token, file] = process.argv.slice(2);
const path = `/vscode-remote-resource?path=${encodeURIComponent(file)}&tkn=${encodeURIComponent(token)}`;
http.get({ host: '127.0.0.1', port: Number(port), path }, (res) => {
	let body = '';
	res.on('data', (d) => (body += d));
	res.on('end', () => {
		const ok = res.statusCode === 200 && body.includes('kodra-smoke');
		console.log(`workspace read: ${res.statusCode} ${JSON.stringify(body.slice(0, 60))}`);
		process.exit(ok ? 0 : 8);
	});
}).on('error', (e) => {
	console.log('workspace read error', e.message);
	process.exit(9);
});
NODE
if [ "$read_rc" -ne 0 ]; then
	ci_error "smoke-server" "the server could not read a workspace file (rc=$read_rc); this is the path 'open a folder' needs"
	exit 1
fi
ci_notice "smoke-server" "the workbench file service read a workspace file with the token"
