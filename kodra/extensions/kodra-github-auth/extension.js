/*---------------------------------------------------------------------------------------------
 *  Kodra GitHub authentication.
 *
 *  Registers the `github` authentication provider — the id VS Code's Git extension and
 *  every GitHub-aware extension look up — but performs the sign-in through the Android
 *  app's OAuth Device Flow, and keeps the token in the Android Keystore.
 *
 *  Why an extension and not the upstream `github-authentication` extension: that one
 *  obtains its token by talking to github.com from the extension host and keeps it in
 *  memory or in SecretStorage. Neither works here — SecretStorage on a fork with no native
 *  keyring writes a file, and the token has to be shared with the app's native git
 *  credential helper, which runs outside the extension host. So this extension asks the
 *  app for the token over the same loopback channel the helper uses, and native code
 *  decrypts it with a Keystore key that never leaves the device.
 *
 *  The channel is authenticated by a 32-byte secret in a 0600 file inside the app's
 *  private data directory. Nothing outside the app's UID can read it, and the token never
 *  appears on a command line, in an environment variable or in a log.
 *--------------------------------------------------------------------------------------------*/

const vscode = require('vscode');
const fs = require('fs');
const http = require('http');
const path = require('path');

const PROVIDER_ID = 'github';
const PROVIDER_LABEL = 'GitHub';
const DEFAULT_SCOPES = ['read:user', 'repo', 'workflow'];

/** Locates the app's prefix; the server passes it so no path is guessed in JS. */
function prefix() {
	if (process.env.KODRA_PREFIX) return process.env.KODRA_PREFIX;
	// Fallback for a manually launched server: HOME is <files>/home, prefix is <files>/usr.
	if (process.env.HOME) return path.resolve(process.env.HOME, '..', 'usr');
	throw new Error('KODRA_PREFIX is not set');
}

function channelFile(name) {
	return path.join(prefix(), 'etc', 'kodra', name);
}

/**
 * One request, one reply, then the socket closes. Deliberately not a persistent
 * connection: the channel only lives as long as the app process, and a pooled socket
 * would fail every call after the server is restarted.
 */
function call(op, timeoutMs = 15000) {
	return new Promise((resolve, reject) => {
		let secret, port;
		try {
			secret = fs.readFileSync(channelFile('credential-secret'), 'utf8').trim();
			port = Number(fs.readFileSync(channelFile('credential-port'), 'utf8').trim());
		} catch (e) {
			return reject(new Error(`Kodra's credential channel is unavailable: ${e.message}`));
		}
		const req = http.request({ host: '127.0.0.1', port, method: 'POST', path: '/', timeout: timeoutMs }, res => {
			let body = '';
			res.setEncoding('utf8');
			res.on('data', c => (body += c));
			res.on('end', () =>
				body.startsWith('error ') ? reject(new Error(body.slice(6).trim())) : resolve(parse(body)));
		});
		req.on('timeout', () => req.destroy(new Error('Kodra did not answer in time')));
		req.on('error', reject);
		req.end(`${op}\n${secret}\n`);
	});
}

function parse(body) {
	const out = {};
	for (const line of body.split('\n')) {
		const at = line.indexOf('=');
		if (at > 0) out[line.slice(0, at)] = line.slice(at + 1);
	}
	return out;
}

async function fetchAccount(token) {
	// Best effort: a session is useful without a login name, and an offline device must
	// still show the account it signed in with rather than an error.
	try {
		const res = await fetch('https://api.github.com/user', {
			headers: {
				Authorization: `Bearer ${token}`,
				Accept: 'application/vnd.github+json',
				'User-Agent': 'kodra'
			}
		});
		if (!res.ok) return undefined;
		const user = await res.json();
		return { id: String(user.id), label: user.login };
	} catch {
		return undefined;
	}
}

async function sessionFor(scopes) {
	const token = await call('token')
		.then(reply => reply.token)
		.catch(() => undefined);
	if (!token) return [];
	const account = (await fetchAccount(token)) ?? { id: 'kodra-github', label: 'GitHub' };
	return [
		{
			id: 'kodra-github',
			accessToken: token,
			account,
			// The Device Flow grants what the OAuth app was authorised for; reporting the
			// requested scopes is what the upstream provider does as well, and the token is
			// validated by the first API call that uses it.
			scopes: scopes && scopes.length ? scopes : DEFAULT_SCOPES
		}
	];
}

function activate(context) {
	const emitter = new vscode.EventEmitter();
	context.subscriptions.push(emitter);

	const provider = {
		onDidChangeSessions: emitter.event,
		getSessions: scopes => sessionFor(scopes),
		async createSession(scopes) {
			// `signin` starts the Device Flow inside the app: it opens the verification page
			// and keeps the user code in a notification, because a workbench modal would be
			// dismissed by the switch to the browser.
			await call('signin');
			const deadline = Date.now() + 5 * 60 * 1000;
			while (Date.now() < deadline) {
				const sessions = await sessionFor(scopes);
				if (sessions.length) {
					emitter.fire({ added: sessions, removed: [], changed: [] });
					return sessions[0];
				}
				await new Promise(resolve => setTimeout(resolve, 2000));
			}
			throw new Error('GitHub sign-in was not completed in time');
		},
		async removeSession() {
			await call('erase').catch(() => undefined);
			emitter.fire({ added: [], removed: [], changed: [] });
		}
	};

	context.subscriptions.push(
		vscode.authentication.registerAuthenticationProvider(PROVIDER_ID, PROVIDER_LABEL, provider, {
			supportsMultipleAccounts: false
		}),
		// The welcome dialog calls this rather than the auth API, so the button works even
		// before anything else has asked for a session.
		vscode.commands.registerCommand('kodra.github.signIn', async () => {
			const session = await vscode.authentication.getSession(PROVIDER_ID, DEFAULT_SCOPES, {
				createIfNone: true
			});
			vscode.window.showInformationMessage(`Signed in to GitHub as ${session.account.label}.`);
			return session;
		}),
		vscode.commands.registerCommand('kodra.github.signOut', async () => {
			await provider.removeSession();
		})
	);

	// The Accounts badge is populated from getSessions at startup, so an already signed-in
	// device shows GitHub without waiting for another extension to ask.
	sessionFor(DEFAULT_SCOPES).then(sessions => {
		if (sessions.length) emitter.fire({ added: sessions, removed: [], changed: [] });
	});
}

function deactivate() {}

module.exports = { activate, deactivate };
