# Privacy

This page describes j3 0.1.8. It says when j3 goes online, what it starts on your computer, and what it stores.

j3 has no online service and no account of its own. The app framework under it can send usage statistics, surveys and error reports, and look for updates. All of that is turned off.

## When j3 goes online

### For agents

| When | Where | What |
|-|-|-|
| Claude Code is installed and shown in the pickers, and the adapter that this version of j3 needs is not there yet: when j3 starts, when you install Claude Code or turn it on, or with your first message | `registry.npmjs.org`, or the registry in your npm settings. When no Node.js runs on this system, or when npm fails: `github.com/agentclientprotocol` | `npm`, your own or that of j3's Node.js, downloads the adapter into j3's folder, about 11 MB. From GitHub j3 downloads it itself, about 230 MB. Each file is checked by its checksum. After a failure j3 tries again at its next start, with a message, or when you press Try again. Codex's adapter is part of j3 |
| Claude Code or Codex is installed and shown in the pickers, and this computer has no Node.js that is new enough for its adapter: when j3 starts, when you install the agent or turn it on, or with your first message | `nodejs.org` | j3 downloads a Node.js of its own into its folder, 34 to 59 MB, once for both agents, and checks it by its checksum. Only the adapters use it. The adapter of Claude Code then comes through its npm |
| You open an empty thread or its model picker | The agent's own service | j3 starts Claude Code or Codex without a message, or runs `agy models` for Antigravity, to learn the models. About once a day for each agent, and again after a new version. If the adapter is not there yet, this waits for it and downloads nothing. An agent that is not installed is not started |
| You send a message, at most once in 24 hours for the agent of that thread. Also when you open Settings › Agents, update an agent there, or press Check again | `downloads.claude.ai`, `registry.npmjs.org`, `formulae.brew.sh`, `releases.openai.com`, `opencode.ai` or Antigravity's update server | j3 asks for the newest version of the agent, at the place that belongs to the way you installed it. Settings use an answer again for 6 hours. j3 does not ask when it starts, and not on a timer |
| You press Run in the Install window | The maker's server, Homebrew, WinGet or npm | The maker's own command runs in a terminal. You see the command first. Some commands download a script and run it |
| After a reply in a thread | The agent's own service | Claude Code makes a suggestion for your next message by itself. For Codex, while the thread is in view, j3 sends a separate short request to a small model of Codex: the end of your last message and of the last reply. j3 hides the secrets that it recognizes. This can use a little of your plan. Other agents are not asked |
| You press Update for an agent | The agent's maker | The agent's own `update` command runs in a terminal that you see. The agent downloads the update, not j3 |
| You open the usage popup or press Refresh in it, and every five minutes while a Codex thread works | Codex's own service, through your own `codex` | j3 asks for your usage limits |
| You open the usage popup or press Refresh in it, and every five minutes while an Antigravity thread works | Antigravity's own service, through your own `agy` | j3 runs `agy usage --json` to read your usage limits (no model call, no conversation entry) |

The download in the background, the check for new versions and the suggestions are on at first. Each has a switch in Settings › Agents › Updates:

- **Look for new versions of agents** turns off the check and the notice in threads. j3 sends no account and no id with it. As any site, those places see your internet address.
- **Download adapters in the background** turns off the downloads before your first message, of the adapter and of Node.js. They then come with that message, or when you press Download now.
- **Suggest the next message** turns off the suggestions. Claude Code goes on making them in open threads until it starts again.

The downloads of Node.js and of the adapter from GitHub use the proxy of j3's settings, or that of your environment. npm uses its own settings, and that proxy where they name none.

### For git and GitHub

| When | What |
|-|-|
| You clone a repository, push from j3, or press Initialise for submodules | Your own `git` goes online |
| You fetch or pull | The same. Fetching in the background is off until you turn it on in Settings › Git and pull requests |
| The Pull requests window is shown | Your own `gh` reads the pull requests: when the window opens, when you change the project, branch or choice in it, and on Refresh. At most once a minute for each project |
| An agent waits for a run, the checks of a pull request or a release | Your own `gh` asks GitHub every 30 seconds, or every 60 for a release, until it ends or the time is over. After a failure it asks less often. It goes on after a restart of j3. Stop waiting ends it |
| An agent reads or changes an issue of the project's repository, or a card on its board | Your own `gh`, through j3's own tools. j3 shows you each change first. In Full access a change goes at once, and also after you chose Don't ask again in this thread. In Plan it is refused. When an agent reads an issue, `gh` also names your GitHub account, so that j3 can mark your own words as yours |
| You open Commit & PR, create or review a pull request, post a comment, or press Review feedback | Your own `gh` reads or writes that pull request |

j3 never reads the password or the token of `gh`.

### For j3 itself

| When | Where | What |
|-|-|-|
| You choose Check for Updates | `api.github.com` | j3 asks for its newest release. It never looks by itself |
| You press Download there | GitHub's download servers | j3 downloads the file and its checksum, and checks them |
| You turned on the plugin marketplace in Settings › Plugins | The public plugin marketplace of the platform that j3 is built on (see Credits in the README) | j3 asks for its list. The platform can also check and update plugins there when it takes over settings from an older version. This is off until you turn it on |

To turn off Check for Updates, use **Look for new versions of j3** in Settings › Agents › Updates.

### For what you read

- **Pictures from the web** in a message or a Markdown file load only after you press Load, or from a host that you chose with Always from.
- **Links** open in your system's browser when you click them. A link to a server on your own computer opens in the built-in browser, where that can run.
- **The built-in browser** loads the pages that you or an agent open. Words that are not an address go to Google Search when you press Enter. In Supervised, j3 asks before an agent first acts on a site. In every mode, it asks before an agent first uses an address on your computer or local network, except for one that you typed or opened in the thread. In a page from a file of your computer, an agent can only read. j3 judges by the address: it does not notice a public name that leads to a private address.

## What agents do

- Agents send your messages, and the code they read, to their own services, as they do in a terminal. What they do with it is in their own terms.
- Agents and project commands run with your environment, and they can go online by themselves. An agent can also run `gh` or `git push` itself, as any other command. j3 shows no card for that: the thread's mode and the rules that you saved decide whether it asks you. A setup command that you approved for a project runs by itself when a thread gets a new worktree.
- If you turn on **Threads may message each other** for a project, an agent can also read the other threads of that project. This is off until you turn it on.
- **Review** and **Generate** for a commit message also send the changes to an agent.
- When you picked a reviewer for a thread, the thread's agent can start a review by itself, at most three times in an hour. The review uses your account with the reviewer.
- A thread can go on by itself when a wait or such a review has ended, at most three times until you act.
- When you change the agent of a thread, your next message carries the conversation to the new agent, up to 20,000 characters of it. **Show what was sent** in the chat shows the text. j3 hides keys and tokens that it recognizes. It cannot recognize every secret.
- Agents have usage limits that reset after some time. If you choose Resume at reset, j3 sends a message by itself at that time, and the thread goes on.

## What j3 starts on your computer

- At its start, j3 runs your login shell to read your `PATH` (macOS and Linux). It does so again when a program is not found, and after an install. Your shell profile runs then, with all that is in it. On Windows j3 reads the `PATH` from the registry instead.
- At its start, j3 also looks for Claude Code and asks it for its `--version`, to know if it needs the adapter. When this computer has no Node.js that is new enough, it does the same for Codex. This does not start an agent. It does not happen when the download in the background is off, or for an agent that is not shown in the pickers.
- The adapters of Claude Code and Codex run on your own Node.js, or on j3's own when yours is missing or too old. j3's own is on nobody's `PATH`. When Claude Code's came from GitHub, it needs none.
- The welcome page, Settings › Agents, the agent picker and the start of a thread look for the agents and ask each program for its `--version` and `--help`.
- j3 checks a sign-in only after you press Try again or Check Again, sign in, or update an agent. This sends no message.
- While agents work, j3 asks the system not to go to sleep by itself. On Linux it starts `systemd-inhibit` for that. **Keep the computer awake while agents work** in Settings › Agents turns it off.
- j3 looks for local servers to offer as a preview, and on macOS it checks the signature of a new j3 that you downloaded. It uses the system's own programs and files for this.
- On Ubuntu, the built-in browser needs a rule of the system. j3 adds it only after you press Allow and an administrator's password is given. The rule is the file `/etc/apparmor.d/j3`, and it is about j3's own program only.

## Passwords, keys and sign-ins

- Agents sign in with their own programs, in a terminal. j3 reads nothing from that terminal.
- When your `git` asks for a password, j3 shows the question and gives your answer to git. It is kept in your system's password store only if you choose to remember it. The credential helpers that you set up for git work as they do in a terminal, and can keep passwords in their own way.
- The built-in browser keeps the sign-ins of your own tabs, as other browsers do. Each tab that an agent opens starts with a separate, private profile. On Linux the browser does not use the system's password store for them: whoever can read your files can read them.

## What j3 stores

- **`~/.j3`:** threads with their attachments, messages that you typed and did not send yet, settings, permission rules, workspaces, adapters, j3's own Node.js, worktrees, and the browser's history and bookmarks. The file `agent-versions.json` there says when j3 last asked for the version of each agent, where, and the answer. You can choose another folder for worktrees.
- **Your repositories:** snapshots for going back, as git refs under `refs/j3/`, accepted plans in `docs/plans`, and project commands in `j3.json`.
- **`j3-projects` in your home folder:** repositories that you clone in j3, unless you choose another folder.
- **Your system's folders for app data:** window settings, logs, caches, and the browser's cookies and site data. Clear Browsing Data… in the browser's menu clears the history at once, and cookies and site data at the next start.
- **Linux, `~/.local/share/applications/j3.desktop`:** the entry of j3 in the menu of your programs.
- **npm's cache:** the parts of Claude Code's adapter, as npm keeps all that it downloads. The Codex adapter of j3 0.1.7 can still be there.

Threads are stored as they were written. If you or an agent put a secret into a message, it is in that file.
While a card for a change of a GitHub issue is open, the thread also holds the old text of that issue. j3 hides the secrets that it recognizes in it.
The agents also keep their own history, in their own folders.
