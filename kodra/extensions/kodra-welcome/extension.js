/*---------------------------------------------------------------------------------------------
 *  Kodra first-run dialog.
 *
 *  The upstream welcome page offers a tour of desktop features, most of which do not apply
 *  to a phone in a WebView. What a first launch actually needs is one decision: sign in to
 *  GitHub now, or later. Two buttons, no third-party providers — the Device Flow needs an
 *  OAuth app that the owner of the fork registers, and a button that cannot work is worse
 *  than no button.
 *
 *  The decision is remembered in global state rather than a settings key: it is a
 *  one-time answer, not a preference, and the user is not expected to find it again.
 *--------------------------------------------------------------------------------------------*/

const vscode = require('vscode');

const STATE_KEY = 'kodra.welcome.shown';

const CONTINUE_WITH_GITHUB = 'Continue with GitHub';
const CONTINUE_WITHOUT = 'Continue Without Signing In';

async function run(context) {
	if (context.globalState.get(STATE_KEY)) return;
	// The workbench is created before the first window is visible; a dialog raised inside
	// the activation tick would be attached to a window that is still loading, so it waits
	// for the first fold of the event loop.
	await new Promise(resolve => setTimeout(resolve, 1500));

	const choice = await vscode.window.showInformationMessage(
		'Welcome to Kodra. Sign in to GitHub to clone and push without typing credentials; ' +
			'git works either way, with the bundled credential helper asking again when it needs to.',
		{ modal: true },
		CONTINUE_WITH_GITHUB,
		CONTINUE_WITHOUT
	);
	await context.globalState.update(STATE_KEY, true);

	if (choice !== CONTINUE_WITH_GITHUB) {
		if (choice === CONTINUE_WITHOUT) {
			vscode.window.setStatusBarMessage('Kodra: you can sign in later from the Accounts menu.', 8000);
		}
		return;
	}
	try {
		await vscode.commands.executeCommand('kodra.github.signIn');
	} catch (e) {
		// A fork without a configured OAuth client is the expected case for anyone building
		// from source, so the message says what to set instead of showing a raw failure.
		vscode.window.showWarningMessage(
			`GitHub sign-in is not available in this build: ${e && e.message ? e.message : e}. ` +
				'Set github.oauth.clientId in local.properties (see README) and rebuild.'
		);
	}
}

function activate(context) {
	// Deliberately not awaited: activation must finish, or the extension host reports the
	// extension as slow to start and the workbench shows a warning on every launch.
	run(context).then(undefined, () => undefined);
}

function deactivate() {}

module.exports = { activate, deactivate };
