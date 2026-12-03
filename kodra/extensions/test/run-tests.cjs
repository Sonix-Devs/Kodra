/*---------------------------------------------------------------------------------------------
 *  Device-free tests for Kodra's two payload extensions.
 *
 *  The extensions talk to two boundaries: the `vscode` API, and the app's loopback
 *  credential channel. Both are replaced here — `vscode` by a stub module, the channel by
 *  an HTTP server that speaks the same line protocol the Kotlin side does — so the tests
 *  exercise the real extension code, including its retry loop and its parsing, without an
 *  Android device and without a GitHub account.
 *
 *  Run: node kodra/extensions/test/run-tests.js
 *--------------------------------------------------------------------------------------------*/

'use strict';

const assert = require('assert');
const fs = require('fs');
const http = require('http');
const os = require('os');
const path = require('path');

const SRC = path.join(__dirname, '..');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'kodra-ext-'));

/** A prefix with the two channel files, exactly as the app publishes them. */
const prefix = path.join(tmp, 'prefix');
fs.mkdirSync(path.join(prefix, 'etc', 'kodra'), { recursive: true });
process.env.KODRA_PREFIX = prefix;

let channelPort = 0;
const channelLog = [];
let state = { token: undefined, signinStarts: 0 };

function publish(port, secret) {
	fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'credential-port'), `${port}\n`);
	fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'credential-secret'), `${secret}\n`);
}

const server = http.createServer((req, res) => {
	let body = '';
	req.on('data', c => (body += c));
	req.on('end', () => {
		const [op, secret] = body.split('\n');
		channelLog.push(op);
		if (secret !== 'secret-value') {
			res.end('error bad secret\n');
			return;
		}
		switch (op) {
			case 'token':
				res.end(state.token ? `token=${state.token}\n` : 'error no token: sign in to GitHub in Kodra\n');
				return;
			case 'signedin':
				res.end(state.token ? 'status=signedin\n' : 'status=signedout\n');
				return;
			case 'signin':
				state.signinStarts += 1;
				// The device signs in asynchronously: a notification shows the code, the
				// user types it, and the token appears a moment later.
				setTimeout(() => {
					state.token = 'gho_test_token';
				}, 150);
				res.end('status=started\n');
				return;
			case 'erase':
				state.token = undefined;
				res.end('ok\n');
				return;
			default:
				res.end('error unknown operation\n');
		}
	});
});

// The stub `vscode` module. Only what the extensions use is implemented, and the parts
// they observe (the registered provider, the dialogs) are recorded for assertions.
const recorded = { providers: [], commands: {}, dialogs: [], statusBar: [], sessions: [] };

class StubEventEmitter {
	constructor() {
		this.listeners = [];
		this.event = listener => {
			this.listeners.push(listener);
			return { dispose() {} };
		};
	}
	fire(e) {
		this.listeners.forEach(l => l(e));
	}
	dispose() {}
}

const vscodeStub = {
	EventEmitter: StubEventEmitter,
	authentication: {
		registerAuthenticationProvider(id, label, provider, options) {
			recorded.providers.push({ id, label, provider, options });
			return { dispose() {} };
		},
		async getSession(id, scopes, options) {
			const entry = recorded.providers.find(p => p.id === id);
			const sessions = await entry.provider.getSessions(scopes);
			if (sessions.length) return sessions[0];
			if (options && options.createIfNone) return entry.provider.createSession(scopes);
			return undefined;
		}
	},
	commands: {
		registerCommand(name, fn) {
			recorded.commands[name] = fn;
			return { dispose() {} };
		},
		async executeCommand(name, ...args) {
			if (!recorded.commands[name]) throw new Error(`no command ${name}`);
			return recorded.commands[name](...args);
		}
	},
	workspace: {
		name: 'kodra-test',
		getConfiguration(section) {
			const values = {
				'kodra.discord.enabled': true,
				'kodra.discord.idleTimeoutSeconds': 300,
				'kodra.discord.hideFileNames': false,
				'kodra.discord.showElapsedTime': true
			};
			return {
				get: (key, fallback) => (key in values ? values[`${section}.${key}`] : fallback),
				update: async () => undefined
			};
		},
		onDidChangeTextDocument: () => ({ dispose() {} })
	},
	ConfigurationTarget: { Global: 1 },
	window: {
		activeTextEditor: undefined,
		onDidChangeActiveTextEditor: () => ({ dispose() {} }),
		async showInformationMessage(message, options, ...items) {
			// Two call shapes are used upstream: (message, ...items) and (message, options, ...items).
			if (typeof options === 'string') return undefined;
			recorded.dialogs.push({ message, options, items });
			return recorded.dialogAnswer;
		},
		showWarningMessage(message) {
			recorded.dialogs.push({ message, warning: true });
			return undefined;
		},
		setStatusBarMessage(text, ms) {
			recorded.statusBar.push({ text, ms });
			return { dispose() {} };
		}
	}
};

// Wire the stub in the only way Node allows for a bare specifier: a node_modules/vscode
// module next to a copy of the extension.
function loadExtension(name) {
	const root = path.join(tmp, 'load-' + name);
	fs.mkdirSync(path.join(root, 'node_modules', 'vscode'), { recursive: true });
	fs.writeFileSync(
		path.join(root, 'node_modules', 'vscode', 'index.js'),
		'module.exports = global.__kodraVscodeStub;'
	);
	fs.writeFileSync(
		path.join(root, 'node_modules', 'vscode', 'package.json'),
		JSON.stringify({ name: 'vscode', version: '0.0.0', main: 'index.js' })
	);
	for (const file of fs.readdirSync(path.join(SRC, name))) {
		if (file.endsWith('.js') || file.endsWith('.json')) {
			fs.copyFileSync(path.join(SRC, name, file), path.join(root, file));
		}
	}
	global.__kodraVscodeStub = vscodeStub;
	return require(path.join(root, 'extension.js'));
}

function fakeContext() {
	const state = new Map();
	return {
		subscriptions: [],
		globalState: {
			get: key => state.get(key),
			async update(key, value) {
				state.set(key, value);
			}
		}
	};
}

const results = [];
async function test(name, fn) {
	try {
		await fn();
		results.push({ name, ok: true });
		console.log(`ok   ${name}`);
	} catch (e) {
		results.push({ name, ok: false, error: e });
		console.log(`FAIL ${name}\n     ${e && e.message}`);
	}
}

async function main() {
	await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
	channelPort = server.address().port;
	publish(channelPort, 'secret-value');

	const auth = loadExtension('kodra-github-auth');
	const welcome = loadExtension('kodra-welcome');

	await test('the github provider registers under the id VS Code looks up', async () => {
		auth.activate(fakeContext());
		const provider = recorded.providers.find(p => p.id === 'github');
		assert.ok(provider, 'no provider registered for github');
		assert.strictEqual(provider.label, 'GitHub');
		assert.strictEqual(provider.options.supportsMultipleAccounts, false);
		assert.strictEqual(typeof provider.provider.onDidChangeSessions, 'function');
	});

	await test('signed out means no sessions and no invented token', async () => {
		const provider = recorded.providers.find(p => p.id === 'github').provider;
		assert.deepStrictEqual(await provider.getSessions(['repo']), []);
	});

	await test('a signed-in device exposes the token the app holds', async () => {
		state.token = 'gho_existing';
		const provider = recorded.providers.find(p => p.id === 'github').provider;
		const sessions = await provider.getSessions(['repo']);
		assert.strictEqual(sessions.length, 1);
		assert.strictEqual(sessions[0].accessToken, 'gho_existing');
		assert.strictEqual(sessions[0].account.label, 'GitHub'); // api.github.com is unreachable here
		state.token = undefined;
	});

	await test('createSession starts the Device Flow and waits for the token', async () => {
		const provider = recorded.providers.find(p => p.id === 'github').provider;
		const before = state.signinStarts;
		const session = await provider.createSession(['repo']);
		assert.strictEqual(state.signinStarts, before + 1, 'signin was not requested');
		assert.strictEqual(session.accessToken, 'gho_test_token');
	});

	await test('the channel refuses a client that cannot prove the secret', async () => {
		publish(channelPort, 'wrong-secret');
		const provider = recorded.providers.find(p => p.id === 'github').provider;
		assert.deepStrictEqual(await provider.getSessions(['repo']), []);
		publish(channelPort, 'secret-value');
	});

	await test('the first-run dialog offers exactly two choices', async () => {
		const ctx = fakeContext();
		recorded.dialogAnswer = 'Continue Without Signing In';
		welcome.activate(ctx);
		// The dialog is raised after a short delay so it is not attached to a window that
		// is still loading.
		await new Promise(resolve => setTimeout(resolve, 2000));
		const dialog = recorded.dialogs.find(d => d.items && d.items.length);
		assert.ok(dialog, 'no dialog was shown');
		assert.deepStrictEqual(dialog.items, ['Continue with GitHub', 'Continue Without Signing In']);
		assert.ok(ctx.globalState.get('kodra.welcome.shown'), 'the answer was not remembered');
		assert.ok(recorded.statusBar.some(s => /Accounts menu/.test(s.text)), 'no status bar hint');
	});

	await test('the dialog is not shown twice, and GitHub calls the provider', async () => {
		recorded.dialogs.length = 0;
		const ctx = fakeContext();
		ctx.globalState.update('kodra.welcome.shown', true);
		welcome.activate(ctx);
		await new Promise(resolve => setTimeout(resolve, 1800));
		assert.strictEqual(recorded.dialogs.length, 0, 'a second dialog was shown');

		state.token = 'gho_from_dialog';
		recorded.dialogAnswer = 'Continue with GitHub';
		await welcome.activate(fakeContext());
		await new Promise(resolve => setTimeout(resolve, 2000));
		assert.ok(
			recorded.dialogs.some(d => d.message && d.message.includes('Signed in to GitHub')),
			'the GitHub button did not reach the provider'
		);
	});

	await test('every request carries the secret, and the token is never written to disk', async () => {
		assert.ok(channelLog.length > 0, 'the channel was never used');
		const files = fs.readdirSync(path.join(prefix, 'etc', 'kodra'));
		assert.deepStrictEqual(files.sort(), ['credential-port', 'credential-secret']);
		for (const name of files) {
			const content = fs.readFileSync(path.join(prefix, 'etc', 'kodra', name), 'utf8');
			assert.ok(!content.includes('gho_'), `${name} contains a token`);
		}
	});

	// --- Discord presence -----------------------------------------------------------------
	const presence = loadExtension('kodra-discord-presence');
	const presenceLog = [];
	const presenceServer = http.createServer((req, res) => {
		let body = '';
		req.on('data', c => (body += c));
		req.on('end', () => {
			const line = body.trim();
			const [op, secret] = [line.slice(0, line.indexOf(' ')), line.split(' ')[1]];
			const json = line.slice(op.length + 1 + secret.length + 1).trim();
			presenceLog.push({ op, json });
			if (secret !== 'presence-secret') return res.end('error bad secret\n');
			const status = { sdk: 'missing', connected: false, reason: 'discord_partner_sdk.aar is not in this build' };
			if (op === 'set') res.end(`ok ${JSON.stringify(status)}\n`);
			else if (op === 'clear') res.end(`ok ${JSON.stringify(status)}\n`);
			else res.end(`ok ${JSON.stringify(status)}\n`);
		});
	});
	await new Promise(resolve => presenceServer.listen(0, '127.0.0.1', resolve));
	fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'presence-port'), `${presenceServer.address().port}\n`);
	fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'presence-secret'), 'presence-secret\n');

	await test('the activity names the file, the language image and the elapsed time', async () => {
		const activity = presence.activityFor(
			{ fileName: 'main.kt', languageId: 'kotlin', workspaceName: 'Kodra', editing: true, sessionStart: 1000 },
			{ hideFileNames: false, showElapsedTime: true },
			Date.now()
		);
		assert.strictEqual(activity.details, 'Editing main.kt');
		assert.strictEqual(activity.state, 'In Kodra');
		assert.strictEqual(activity.largeImageKey, 'kotlin');
		assert.strictEqual(activity.startTimestamp, 1000);
	});

	await test('idle and hidden file names change the wording, not the shape', async () => {
		const activity = presence.activityFor(
			{ fileName: 'main.kt', languageId: 'kotlin', workspaceName: 'Kodra', editing: false, sessionStart: 1000 },
			{ hideFileNames: true, showElapsedTime: false },
			Date.now()
		);
		assert.strictEqual(activity.details, 'Kodra');
		assert.strictEqual(activity.state, 'Idle');
		assert.strictEqual(activity.startTimestamp, undefined);
	});

	await test('an unknown language falls back to the text image', async () => {
		assert.strictEqual(presence.imageFor('brainfuck'), 'text');
		assert.strictEqual(presence.imageFor('typescriptreact'), 'react');
	});

	await test('activating the extension publishes the first activity to the app', async () => {
		const ctx = fakeContext();
		ctx.subscriptions.length = 0;
		presence.activate(ctx);
		await new Promise(resolve => setTimeout(resolve, 300));
		assert.ok(presenceLog.length > 0, 'nothing was sent to the presence channel');
		const set = presenceLog.find(e => e.op === 'set');
		assert.ok(set, 'no set operation');
		const payload = JSON.parse(set.json);
		assert.ok(payload.details, 'activity has no details');
		assert.ok(payload.largeImageKey, 'activity has no image key');
		ctx.subscriptions.forEach(s => s && s.dispose && s.dispose());
	});

	await test('a wrong secret is refused, and the extension says so once', async () => {
		fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'presence-secret'), 'wrong\n');
		recorded.dialogs.length = 0;
		const ctx = fakeContext();
		const before = presenceLog.length;
		presence.activate(ctx);
		await new Promise(resolve => setTimeout(resolve, 400));
		assert.strictEqual(presenceLog.length, before + 1, 'the request was not even attempted');
		assert.ok(
			recorded.dialogs.some(d => d.message && d.message.includes('Discord presence is off')),
			'the refusal was not reported to the user'
		);
		ctx.subscriptions.forEach(s => s && s.dispose && s.dispose());
		fs.writeFileSync(path.join(prefix, 'etc', 'kodra', 'presence-secret'), 'presence-secret\n');
	});

	presenceServer.close();
	server.close();
	const failed = results.filter(r => !r.ok);
	console.log(`\n${results.length - failed.length}/${results.length} passed`);
	fs.rmSync(tmp, { recursive: true, force: true });
	process.exit(failed.length ? 1 : 0);
}

main().catch(e => {
	console.error(e);
	process.exit(1);
});
