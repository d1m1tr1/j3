<div align="center">
  <img src="./community-resources/resources/j3.svg" width="100" height="100" />
  <h1>j3</h1>
  <p>A desktop app for working with coding agents.</p>
</div>

j3 runs coding agents such as Claude Code, Codex and Antigravity in threads, side by side.
You see what each agent does, approve what it asks, review its changes and ship them.
Your own code editor stays as it is. j3 is the place where you talk to the agents and check their work.

j3 is built on the open-source IntelliJ Platform, through the [Rebased](https://github.com/DetachHead/rebased) fork.
All of j3's own code is in one bundled plugin, [`plugins/j3`](./plugins/j3).

> [!NOTE]
> j3 is a personal project. Nothing is published yet: there are no releases, no update server and no plugin marketplace.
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

- **j3 never handles, stores or logs** API keys, passwords, tokens, account names, or machine and installation ids.
- **j3 sends nothing to its own servers.** It has none. Platform statistics are turned off, and the plugin marketplace is off.
- **The network:** j3 itself goes online in a few places only:
  - It opens the links you click.
  - It asks your own `gh` about pull requests.
  - It shows web pictures in Markdown only from hosts you allow.
  - For Claude Code and Codex, `npx` gets the ACP adapter package once, when the first thread starts.
  
  The agents talk to their own services, as they do in a terminal.
- **Your data stays in `~/.j3`:** threads, settings, workspaces and worktrees.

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

A development build uses `~/.j3-dev`, not `~/.j3`, so your own threads are safe.
The `tools/dev-app.sh` script in the j3 docs repository starts it and runs dev commands.

## Where to read more

- [`plugins/j3/PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md) lists every file j3 changes outside its plugin, and why.
- The specs, plans, decisions and design boards are in the separate j3 docs repository.
- [`CONTRIBUTING.md`](./CONTRIBUTING.md) is Rebased's own guide, kept for its build notes. Its rules apply to changes sent to Rebased. Rebased does not accept AI-generated code, so j3's code is not for sending there.

## Credits

- [Rebased](https://github.com/DetachHead/rebased) by DetachHead: the git client on the IntelliJ Platform that j3 starts from.
- [IntelliJ Platform](https://github.com/JetBrains/intellij-community) by JetBrains, under the Apache License 2.0.
- [Apache PDFBox](https://pdfbox.apache.org) draws PDF pages.

## Licence

Apache License 2.0. See [`LICENSE.txt`](./LICENSE.txt) and [`NOTICE.txt`](./NOTICE.txt).
