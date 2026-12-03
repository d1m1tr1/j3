<div align="center">
  <img src="./community-resources/resources/j3.svg" width="100" height="100" />
  <h1>j3</h1>
  <p>A desktop app for working with coding agents.</p>
</div>

![j3: threads on the left, a conversation with an approval card in the middle, the thread's changes on the right](.github/assets/screenshot.png)

j3 runs coding agents such as Claude Code, Codex and Antigravity in threads, side by side.
You see what each agent does, approve what it asks, review its changes and ship them.
Your own code editor stays as it is. j3 is the place where you talk to the agents and check their work.

j3 is built on the open-source IntelliJ Platform, through the [Rebased](https://github.com/DetachHead/rebased) fork.
All of j3's own code is in one bundled plugin, [`plugins/j3`](./plugins/j3).

> [!NOTE]
> j3 is a personal project. There are no releases, no update server and no plugin marketplace yet.
> You build the app yourself (see [Build](#build)).

## What j3 does

### Threads

- **A thread is one conversation with one agent** about one project. Threads can run at the same time.
- **The thread list** groups threads by state: working, waiting for you, settled. Each row shows its project, branch, agent and pull request.
- **Workspaces** keep sets of projects apart, for example "Work" and "Home". Open more than one at a time.
- **A worktree per thread:** a thread can work in a git worktree of its own, so two agents never edit the same checkout.
- **Archive** hides a settled thread. It deletes nothing.
- **Threads can talk:** send a passage to another thread, or ask another thread a question. You see everything that passes.

### Control

- **Permission modes:**
  - **Supervised:** the agent asks before every edit and command.
  - **Auto-accept edits:** edits inside the thread's folder go through; commands ask.
  - **Auto:** the agent's own review decides, where the agent has one.
  - **Full access:** nothing asks.
  - **Plan:** the agent proposes, and changes nothing until you accept.
- **Project rules:** a project's `j3.json` can refuse commands (`never`) or always ask about them (`ask`). A cloned repository can only make j3 stricter, never looser.
- **Checkpoints:** go back to any earlier message. The agent's file changes are undone with it.
- **Continue at reset:** when an agent hits its usage limit, j3 can continue the thread when the limit resets.

### Review and ship

- **Changes:** see what a thread changed since it started, or what is not committed yet, file by file.
- **Review:** one press starts a read-only thread that reviews the changes. Its findings come back only when you send them.
- **Commit message:** Generate asks the thread's agent for a message. Your own text is never replaced.
- **Commit & PR:** one sheet shows the commit, the push and the pull request before anything runs. Nothing is pushed or posted without a button that names it.
- **Pull requests** come from your own `gh`. j3 never reads its sign-in.

### Code

- **Files:** browse a project, or only its changed files.
- **Navigation without a language server:** ⌘B (go to declaration), ⌥F7 (find usages) and ⌘F12 (file structure) work in read-only file tabs.
  - Go, PHP, TypeScript/JavaScript, Swift, Rust and CSS/SCSS/Less use j3's own index. When the answer is not certain, j3 shows a list or says why. It never guesses.
  - Java, Kotlin and Python use the platform's own language plugins.
- **Markdown** shows as GitHub does: tables, task lists, notes, footnotes, images and links.
- **Pictures and PDFs** open in their own tabs.

### Agents

j3 talks to agents through the [Agent Client Protocol](https://agentclientprotocol.com) (ACP).

| Agent | State |
|-|-|
| Claude Code | Supported |
| Codex | Supported |
| Antigravity | Supported from the CLI version that has `agy acp` |
| OpenCode, Gemini CLI, GitHub Copilot CLI | Supported where the installed CLI has an ACP mode |
| Cursor, Grok Build | Not supported: no ACP mode |
| Your own | Add any ACP command in Settings › Agents |

- **j3 does not install agents.** Each agent's own CLI must be on your `PATH`.
- **Sign-in stays in each CLI.** j3 opens a terminal with the CLI's own sign-in command when one is needed.
- **Update:** an agent whose CLI has its own `update` command gets an Update button in Settings › Agents. The command runs in a terminal you can see.

## Privacy

- **j3 never asks for your API keys, passwords or tokens, and never stores or sends them itself.** Agents sign in through their own CLIs.
  - One exception is git: when your own `git` asks for a password, j3 shows the question and gives your answer to git. It is kept in your system's password store only if you choose to remember it.
- **Agents run with your environment, as they do in a terminal.** Threads are stored on your disk as written: if you or an agent put a secret into a message, it is in that thread's file.
- **j3 sends nothing to its own servers.** It has none. Nothing goes to the makers of the platform either: usage statistics, surveys, error reports and the checks for updates are turned off. The plugin marketplace is off until you turn it on.
- **The network:** nothing goes online by itself. j3 goes online in these places only, each after something you do:
  - It opens the links you click.
  - It asks your own `gh` about pull requests: while the Pull requests window is shown, and when you create or review one.
  - It shows web pictures in Markdown only from hosts you allow.
  - At your first Claude Code thread, j3 itself downloads Claude's ACP adapter, once, from `github.com/agentclientprotocol`.
  - At your first Codex thread, `npx` gets Codex's ACP adapter, once.
  - Your own `git` goes online when you clone, fetch, pull or push. Git fetches in the background only if you turn that on in Settings › Git and pull requests.
  - It asks the plugin marketplace only after you turn it on in Settings › Plugins.

  The agents talk to their own services, as they do in a terminal:
  - A thread runs its agent.
  - The welcome page, Settings › Agents and the agent picker look for the agents on your disk, and ask each CLI for its `--version` and `--help` only.
  - j3 starts an agent's program to check its sign-in only when you press Try again or Check Again for it, and after you sign in or update it. It downloads nothing and sends no prompt.
  - j3 asks your own `codex` for your limits when you open the usage popup, and every five minutes while a Codex thread is working.
- **Your shell profile runs once at start.** j3 starts your own login shell one time to read your `PATH`, so that it finds your tools. What your profile does then is yours.
- **Your data stays on your machine, in `~/.j3`:** threads, settings, workspaces and worktrees. Worktrees go to another folder if you set one in Settings › Worktrees.

## Build

You need macOS on Apple Silicon. Other systems are not tried yet.

```bash
./installers.cmd -Dintellij.build.target.os=current \
  -Dintellij.build.target.arch=aarch64 \
  -Dintellij.build.skip.build.steps=maven_artifacts
```

The image is `out/idea-ce/artifacts/j3-aarch64.dmg`.
Open it and drag `j3.app` to Applications.

> [!WARNING]
> The app is not signed. On first start, macOS may say that `j3.app` is damaged. It is not. Remove the download mark:
> ```bash
> xattr -rd com.apple.quarantine /Applications/j3.app
> ```

### Run the tests

```bash
./bazel.cmd test //plugins/j3:j3-tests_test
```

### Run a development build

See [`CONTRIBUTING.md`](./CONTRIBUTING.md). A development build keeps its threads in a folder of its own, so your own `~/.j3` stays safe.

## Where to read more

- [`plugins/j3/PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md) lists every file j3 changes outside its plugin, and why.
- [`CONTRIBUTING.md`](./CONTRIBUTING.md): how to build, test and change j3.
- [`SECURITY.md`](./SECURITY.md): how to report a security problem.

## Credits

- [Rebased](https://github.com/DetachHead/rebased) by DetachHead: the git client on the IntelliJ Platform that j3 starts from.
- [IntelliJ Platform](https://github.com/JetBrains/intellij-community) by JetBrains, under the Apache License 2.0.
- [Apache PDFBox](https://pdfbox.apache.org) draws PDF pages.

## Licence

Apache License 2.0. See [`LICENSE.txt`](./LICENSE.txt) and [`NOTICE.txt`](./NOTICE.txt).
