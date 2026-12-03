// Makes a dying node process say why, even when it exits before flushing.
//
// Loaded with `node --require`, so it runs before the server's first line. Two things are
// patched:
//
//   * console writes become synchronous `fs.writeSync` calls. On a pipe, `console.log` is
//     asynchronous, and a program that calls `process.exit()` — which the VS Code server
//     does when its startup fails — can exit with every message still queued. That is why
//     the failed runs showed two linker warnings and nothing else: those come from the
//     dynamic linker on fd 2, not from JavaScript.
//   * an `exit` listener prints the exit code and the JavaScript stack that led to it,
//     which turns "exited 1, silence" into a location.
//
// It must not change behaviour when things work: nothing is wrapped that the server calls
// once it is running, and no argument or exit code is altered.
'use strict';

const fs = require('fs');
const util = require('util');

function writeSync(fd, args) {
	try {
		const text = args
			.map((a) => (typeof a === 'string' ? a : util.inspect(a, { depth: 3, breakLength: 120 })))
			.join(' ');
		fs.writeSync(fd, text + '\n');
	} catch (_) {
		// A closed pipe is not worth crashing over; the process is already on its way out.
	}
}

for (const name of ['log', 'info', 'debug', 'dir']) {
	console[name] = (...args) => writeSync(1, args);
}
for (const name of ['warn', 'error', 'trace']) {
	console[name] = (...args) => writeSync(2, args);
}

process.on('exit', (code) => {
	writeSync(2, [
		`[kodra-preload] process.exit(${code})`,
		`[kodra-preload] argv: ${process.argv.slice(1).join(' ')}`,
		`[kodra-preload] cwd: ${process.cwd()} node: ${process.version}`,
		`[kodra-preload] stack: ${new Error('exit').stack.split('\n').slice(2, 8).join(' | ')}`,
	]);
});

process.on('uncaughtException', (err) => {
	writeSync(2, [`[kodra-preload] uncaught: ${err && err.stack ? err.stack : err}`]);
	process.exit(1);
});

process.on('unhandledRejection', (reason) => {
	writeSync(2, [`[kodra-preload] unhandled rejection: ${reason && reason.stack ? reason.stack : reason}`]);
});
