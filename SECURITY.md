<!-- Modified by j3. -->
# Security

## Reporting a problem

Please report a security problem in j3 privately, through GitHub's **Report a vulnerability** button on this repository's **Security** tab. Do not open a public issue for it.

Say what you found, which version or commit you used, and how to reproduce it. You will get an answer as soon as possible.

## What is in scope

- j3's own code in `plugins/j3`.
- The files j3 changes in the platform, listed in [`plugins/j3/PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md).

A problem in the platform that j3 is built on belongs to its makers: see their [security policy](https://www.jetbrains.com/privacy-security/). A problem in an agent CLI (Claude Code, Codex, Antigravity and others) belongs to that agent's vendor.

## What j3 promises

- j3 never asks for your API keys or tokens, and never stores or logs them itself. When your own `git` asks for a password, j3 shows the question and gives your answer to git. [`PRIVACY.md`](./PRIVACY.md) says where it is kept.
- A thread is stored as written. A secret that you or an agent put into a message is in that file. While a card for a change of a GitHub issue is open, the thread also holds the old text of that issue, with the secrets that j3 recognizes hidden.
- Agents sign in through their own CLIs. j3 opens a terminal with the CLI's own sign-in command and reads nothing back.
- A cloned repository's `j3.json` can only make j3 stricter, never looser.
- j3 itself pushes and posts nothing without a button press that names it, except GitHub issue changes when the thread is in Full access or you chose "Don't ask again in this thread". An agent can also run `git push` or `gh` itself, as any other command: then the thread's mode and the rules that you saved decide.
