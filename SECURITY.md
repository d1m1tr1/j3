<!-- Modified by j3. -->
# Security

## Reporting a problem

Please report a security problem in j3 privately, through GitHub's **Report a vulnerability** button on this repository's **Security** tab. Do not open a public issue for it.

Say what you found, which version or commit you used, and how to reproduce it. You will get an answer as soon as possible.

## What is in scope

- j3's own code in `plugins/j3`.
- The files j3 changes in the platform, listed in [`plugins/j3/PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md).

A problem in the IntelliJ Platform itself belongs upstream, to JetBrains: see their [security policy](https://www.jetbrains.com/privacy-security/). A problem in an agent CLI (Claude Code, Codex, Antigravity and others) belongs to that agent's vendor.

## What j3 promises

- j3 never handles, stores or logs API keys, passwords, tokens, account names, or machine and installation ids.
- Agents sign in through their own CLIs. j3 opens a terminal with the CLI's own sign-in command and reads nothing back.
- A cloned repository's `j3.json` can only make j3 stricter, never looser.
- Nothing is pushed or posted without a button press that names it, except GitHub issue changes when the thread is in Full access or you chose "Don't ask again in this thread".
