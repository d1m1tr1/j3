<!-- The j3 contributors modified this file. -->
<div align="center">
  <img src="./community-resources/resources/j3.svg" width="96" height="96" alt="" />
  <h1>j3</h1>
  <p>A desktop app for working with coding agents.</p>
</div>

<img src=".github/assets/screenshot.png" alt="The j3 window, half in the light theme and half in the dark one. Left: a list of threads, one waiting for approval, one working, two done. Middle: a conversation in which the agent asks to run a command. Right: the files that the thread changed.">

j3 runs coding agents such as Claude Code and Codex in threads, side by side.
A thread is one conversation, usually about one project.
You see what each agent does, answer what it asks, review its changes and ship them.
j3 does not replace your code editor: it is the place where you talk to the agents and check their work.

## Download

**[Download the latest release](https://github.com/d1m1tr1/j3/releases/latest)**

| System | File | State |
|-|-|-|
| macOS, Apple Silicon | [`j3-aarch64.dmg`](https://github.com/d1m1tr1/j3/releases/latest/download/j3-aarch64.dmg) | Signed and notarized |
| Windows, x64 | [`j3.exe`](https://github.com/d1m1tr1/j3/releases/latest/download/j3.exe) (installer) or [`j3.win.zip`](https://github.com/d1m1tr1/j3/releases/latest/download/j3.win.zip) | Not signed. Tried: the basics work, some parts do not yet |
| Linux, x64 | [`j3.tar.gz`](https://github.com/d1m1tr1/j3/releases/latest/download/j3.tar.gz) | Not signed. Tried in part |

- **macOS:** open the image and drag j3 to Applications. There is no build for Macs with an Intel chip.
- **Windows:** Windows warns that the publisher is unknown. Threads, changes, commits, worktrees and the terminal work. Not yet: j3's own tools for agents, putting files back, live output of background commands, and search by symbol. The installer does not run on Windows on ARM.
- **Linux:** unpack the archive and start `j3/bin/j3`. We tried j3 on Ubuntu in a build for ARM, and only the start of this x64 build.
- **Windows and Linux:** there is no built-in browser there. If something does not work, please [open an issue](https://github.com/d1m1tr1/j3/issues).

**Before your first thread:** you need at least one agent on your computer. j3 finds the ones you have and helps you install another. Pull requests need the [GitHub CLI](https://cli.github.com), `gh`.

## What you can do

- **Run several agents at once.** Each thread can have its own git worktree, a separate working copy of the project, so two agents do not edit the same files. The thread list puts the threads that wait for you first.
- **Decide what an agent may do.** Each thread has a mode, from Plan and Supervised, where you answer what the agent asks to edit or run, up to Full access. New threads start in Auto, where the agent itself decides what to ask about, or in Auto-accept edits if the agent has no Auto. You can change this in the settings.
- **Review the changes and ship them.** See what a thread changed, file by file. Pick a reviewer for the thread, which can be another agent, and ask it for a review. j3 holds a review to reading: it compares the folder before and after, and tells you if something changed. Then commit, push and open a pull request from one window that shows each step before it runs.
- **Change the agent in the middle of a thread.** j3 shows what stops and what the new agent gets. Nothing goes to it until your next message.
- **Go back.** Cut a conversation back to an earlier message. In a thread with its own worktree, j3 can also put the files back as they were then (macOS and Linux).
- **Read the code.** Browse the project, go to a declaration and find usages, without setting up a language server (macOS and Linux). This works for Go, PHP, TypeScript, JavaScript, Swift, Rust, CSS, Java, Kotlin and Python.
- **Use a browser beside the conversation** (macOS). Open your local site or any page. The agent can read a page, click and type. In a page from a file of your computer it can only read. Take over stops its access to that tab.
- **Let threads work together.** An agent can start another thread. j3 asks you first, unless you allow it for the project. If you turn it on for a project, threads can also read each other and send messages.
- **Let an agent ask, wait and get a second opinion.** It can show you a page or a picture and ask up to four questions at once. It can wait for a GitHub run without using tokens, and ask the thread's reviewer for a second opinion. When a wait or an opinion has ended, it goes on by itself, at most three times until you act.
- **Let an agent work on GitHub issues.** It can read the issues of the project's repository, and create, edit, comment on, close and move them. With these tools j3 shows you each change first, unless the thread has Full access or you chose Don't ask again. An agent can also run `gh` or `git push` itself, as any other command: then the thread's mode and the rules that you saved decide.
- **Start your next message with one key.** After a reply, j3 can suggest it. Only you send it, and you can turn this off.

## Agents

j3 talks to agents through the [Agent Client Protocol](https://agentclientprotocol.com) (ACP), an open standard for apps and coding agents.

| Agent | State |
|-|-|
| Claude Code | Supported, from version 2.1.327 |
| Codex | Supported, from version 0.166.0 |
| Antigravity | Supported if your version has `agy acp` |
| OpenCode, Gemini CLI, GitHub Copilot CLI | Supported if your version has an ACP mode |
| Cursor, Grok Build | Not supported |
| Any other agent | Add its ACP command in Settings › Agents |

- Threads run the program that you installed, and you sign in with that program. If an agent is missing, j3 shows the maker's own install command and runs it when you press Run. On Windows it does this for Claude Code, Codex and Antigravity, and shows the maker's page for the others.
- When a new version of an agent is out, a thread says so and offers Update. j3 updates no agent by itself.
- Claude Code and Codex also need an adapter, a small program between j3 and the agent. Codex's is part of j3. Claude Code's, about 11 MB, is downloaded once for each version, in the background when Claude Code is installed. They run on Node.js 22 or newer (20 for Codex). When this computer has none, j3 downloads its own, 34 to 59 MB, for the adapters only.
- Gemini CLI no longer works with personal Google accounts. It needs a paid API key, Vertex AI or a company licence.
- Claude Code, Codex, Antigravity and most agents that you add can review. OpenCode, Gemini CLI and GitHub Copilot CLI cannot yet: j3 has not tested whether they ask before they change a file.

## Privacy

- j3 has no online service and no account of its own. It sends no usage statistics and no error reports.
- Agents send your messages and code to their own services, as they do in a terminal.
- Threads and settings stay on your computer, in `~/.j3`. A thread is stored as written, with any secret that is in it.
- j3 goes online for a few things of its own, such as an agent's adapter or a check for new versions. [`PRIVACY.md`](./PRIVACY.md) lists them, and says what you can turn off.

## Build and contribute

Issues are welcome. Before a large change, open an issue first.

- [`CONTRIBUTING.md`](./CONTRIBUTING.md): how to build, test and change j3.
- [`SECURITY.md`](./SECURITY.md): how to report a security problem in private.
- [`plugins/j3`](./plugins/j3): j3's own code. [`PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md) lists what j3 changes outside of it, and why.

## Credits

- [IntelliJ Platform](https://github.com/JetBrains/intellij-community) by JetBrains: the base of the app.
- [Rebased](https://github.com/DetachHead/rebased) by DetachHead: the fork of that platform from which j3 starts.
- [Apache PDFBox](https://pdfbox.apache.org) draws PDF pages.

j3 is not a product of JetBrains or of the makers of the agents.

## Licence

j3 is licensed under the [Apache License 2.0](./LICENSE.txt).

It includes code from the projects named above. See [`NOTICE.txt`](./NOTICE.txt) for the credits and [`PLATFORM_EDITS.md`](./plugins/j3/PLATFORM_EDITS.md) for the changes. Third-party software keeps its own licences; they come with the app.
