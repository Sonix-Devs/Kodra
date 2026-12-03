/*---------------------------------------------------------------------------------------------
 *  Kodra Discord presence.
 *
 *  The desktop extension opens a local Discord IPC socket (`discord-rpc`) from the extension
 *  host and writes activities into it. Android has no such socket, so this extension keeps
 *  the same logic — what activity to publish, when to publish it, what to show for each
 *  language and workspace — and replaces only the transport: it writes the activity to the
 *  app's presence channel, which is a loopback socket authenticated by a secret file that
 *  only the app's UID can read.
 *
 *  Everything the Discord SDK needs — the client connection, the images, the application id —
 *  lives in `DiscordPresence.kt`. This file never imports a Discord library and works on any
 *  desktop too; what it cannot do without the SDK is *show* the activity, and it says so once
 *  instead of failing silently.
 *--------------------------------------------------------------------------------------------*/

const vscode = require('vscode');
const fs = require('fs');
const http = require('http');
const path = require('path');

const STATUS_INTERVAL_MS = 15_000;

/** Language id → the asset key the Discord application should have uploaded. */
const LANGUAGE_IMAGES = {
	typescript: 'typescript',
	typescriptreact: 'react',
	javascript: 'javascript',
	javascriptreact: 'react',
	json: 'json',
	jsonc: 'json',
	markdown: 'markdown',
	html: 'html',
	css: 'css',
	scss: 'sass',
	less: 'less',
	python: 'python',
	rust: 'rust',
	go: 'go',
	java: 'java',
	kotlin: 'kotlin',
	c: 'c',
	cpp: 'cpp',
	csharp: 'csharp',
	php: 'php',
	ruby: 'ruby',
	shellscript: 'shell',
	yaml: 'yaml',
	xml: 'xml',
	sql: 'sql',
	dockerfile: 'docker',
	git: 'git',
	swift: 'swift',
	lua: 'lua',
	plaintext: 'text'
};

function imageFor(languageId) {
	return LANGUAGE_IMAGES[languageId] || 'text';
}

function prefix() {
	if (process.env.KODRA_PREFIX) return process.env.KODRA_PREFIX;
	if (process.env.HOME) return path.resolve(process.env.HOME, '..', 'usr');
	throw new Error('KODRA_PREFIX is not set');
}

function channelFile(name) {
	return path.join(prefix(), 'etc', 'kodra', name);
}

/** One request per connection, like the credential channel. */
function call(op, payload, timeoutMs = 4000) {
	return new Promise((resolve, reject) => {
		let secret, port;
		try {
			secret = fs.readFileSync(channelFile('presence-secret'), 'utf8').trim();
			port = Number(fs.readFileSync(channelFile('presence-port'), 'utf8').trim());
		} catch (e) {
			return reject(new Error(`Kodra's presence channel is unavailable: ${e.message}`));
		}
		const body = payload === undefined
			? `${op} ${secret}\n`
			: `${op} ${secret} ${JSON.stringify(payload)}\n`;
		const req = http.request({ host: '127.0.0.1', port, method: 'POST', path: '/', timeout: timeoutMs }, res => {
			let reply = '';
			res.setEncoding('utf8');
			res.on('data', c => (reply += c));
			res.on('end', () => {
				if (!reply.startsWith('ok ')) return reject(new Error(reply.trim()));
				const json = reply.slice(3).trim();
				resolve(json ? JSON.parse(json) : {});
			});
		});
		req.on('timeout', () => req.destroy(new Error('the presence service did not answer in time')));
		req.on('error', reject);
		req.end(body);
	});
}

/**
 * The activity for a given moment. Pure, so the tests can drive it without an editor:
 * the caller passes what the editor currently shows.
 */
function activityFor(state, options, now) {
	const parts = [];
	const file = state.fileName;
	const workspace = state.workspaceName || 'a workspace';
	if (state.editing) {
		if (file && !options.hideFileNames) parts.push(`Editing ${file}`);
		else parts.push(`Working on ${workspace}`);
	} else {
		parts.push(file && !options.hideFileNames ? `${file}` : workspace);
	}
	const details = parts[0];
	const activity = {
		details,
		state: state.editing ? `In ${workspace}` : 'Idle',
		largeImageKey: imageFor(state.languageId),
		largeImageText: state.languageId || 'text'
	};
	if (options.showElapsedTime && state.sessionStart) activity.startTimestamp = state.sessionStart;
	return activity;
}

function activate(context) {
	const state = {
		fileName: undefined,
		languageId: 'plaintext',
		workspaceName: vscode.workspace.name,
		editing: true,
		sessionStart: Date.now(),
		lastEdit: Date.now()
	};
	let warned = false;
	let lastSent;
	let timer;

	const options = () => {
		const config = vscode.workspace.getConfiguration('kodra.discord');
		return {
			enabled: config.get('enabled', true),
			idleTimeoutSeconds: config.get('idleTimeoutSeconds', 300),
			hideFileNames: config.get('hideFileNames', false),
			showElapsedTime: config.get('showElapsedTime', true)
		};
	};

	const tick = async () => {
		const opts = options();
		if (!opts.enabled) return;
		state.editing = Date.now() - state.lastEdit < opts.idleTimeoutSeconds * 1000;
		const activity = activityFor(state, opts, Date.now());
		// Only send on change: the channel is cheap but the SDK is not, and Discord rate
		// limits an application that updates more than five times in twenty seconds.
		const encoded = JSON.stringify(activity);
		if (encoded === lastSent) return;
		try {
			const status = await call('set', activity);
			lastSent = encoded;
			if (status.sdk === 'missing' && !warned) {
				warned = true;
				vscode.window.showInformationMessage(
					'Discord presence needs the Discord Social SDK, which this build does not include. ' +
						'The activity is ready to publish as soon as it does.'
				);
			}
		} catch (e) {
			// The service is not running (app in background, or a desktop build): say it once.
			if (!warned) {
				warned = true;
				vscode.window.showInformationMessage(`Discord presence is off: ${e.message}`);
			}
		}
	};

	const onEditor = editor => {
		if (!editor) return;
		state.fileName = editor.document.fileName.split(path.sep).pop();
		state.languageId = editor.document.languageId;
		state.lastEdit = Date.now();
		tick();
	};

	context.subscriptions.push(
		vscode.window.onDidChangeActiveTextEditor(onEditor),
		vscode.workspace.onDidChangeTextDocument(event => {
			if (vscode.window.activeTextEditor && event.document === vscode.window.activeTextEditor.document) {
				state.lastEdit = Date.now();
				tick();
			}
		}),
		vscode.commands.registerCommand('kodra.discord.toggle', async () => {
			const config = vscode.workspace.getConfiguration('kodra.discord');
			const next = !config.get('enabled', true);
			await config.update('enabled', next, vscode.ConfigurationTarget.Global);
			if (!next) await call('clear').catch(() => undefined);
			vscode.window.showInformationMessage(`Discord presence ${next ? 'enabled' : 'disabled'}.`);
		}),
		vscode.commands.registerCommand('kodra.discord.status', async () => {
			const status = await call('status').catch(e => ({ error: e.message }));
			vscode.window.showInformationMessage(`Discord presence: ${JSON.stringify(status)}`);
			return status;
		}),
		{ dispose: () => clearInterval(timer) }
	);

	onEditor(vscode.window.activeTextEditor);
	timer = setInterval(tick, STATUS_INTERVAL_MS);
	tick();
}

function deactivate() {}

module.exports = { activate, deactivate, activityFor, imageFor, LANGUAGE_IMAGES };
