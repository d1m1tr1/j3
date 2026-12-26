package j3.settings

import j3.actions.ProjectActions
import j3.git.lineOf
import j3.setup.AgentKind
import java.nio.file.InvalidPathException
import java.nio.file.Path

/*
 * Settings, the pure parts of the pieces added to phase 10: signing in in a terminal, the worktree folder and the
 * branch prefix, the search over the sections, and the lines of the quick actions page.
 */

// Sign in in a terminal. j3 reads nothing from that tab and logs nothing of it.

const val SIGN_IN_BUTTON: String = "Sign in in a terminal"
const val SIGN_IN_AGAIN: String = "Try again"
const val SIGN_IN_STRIP: String = "This is the agent's own program. j3 reads nothing from this tab and keeps nothing it prints. Close the tab when it is done."

/** The agent's own sign-in command as an argv, never a shell string; null for an agent j3 knows none of: then there is no button. */
fun signInCommand(agent: AgentKind): List<String>? = when (agent) {
  AgentKind.CLAUDE -> listOf("claude")
  AgentKind.CODEX -> listOf("codex", "login")
  AgentKind.OTHER -> null
}

/**
 * The sign-in argv of the agent [agentId]: the built-in agents' own ([signInCommand]), else the catalogue's
 * `loginCommand`; null when none is confirmed, and then there is no button. A program the user [located] for the
 * agent stands in the first word's place, as one word whatever it holds.
 */
fun signInArgv(agentId: String, located: String?): List<String>? {
  val argv = when (agentId) {
    "claude" -> signInCommand(AgentKind.CLAUDE)
    "codex" -> signInCommand(AgentKind.CODEX)
    else -> j3.agents.AGENT_CATALOG.firstOrNull { it.id == agentId }?.loginCommand
  }?.takeIf { it.isNotEmpty() } ?: return null
  return if (located.isNullOrBlank()) argv else listOf(located) + argv.drop(1)
}

/** What a sign-in tab starts: the program found on the agent's `PATH` with its words, the [env] and the [folder]. */
data class SignInStart(val argv: List<String>, val env: Map<String, String>, val folder: String)

/**
 * The start of a sign-in tab for [argv]: its first word found on the `PATH` of [env] (the agent's own, not j3's) or
 * taken as it is when it is a whole path, and the rest as they are, never joined into a line of a shell. Null when
 * there is no program to start.
 */
fun signInStart(
  argv: List<String>, env: Map<String, String>, folder: String, windows: Boolean = j3.agents.ON_WINDOWS, pathExt: String? = null,
): SignInStart? {
  val program = argv.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
  fun runnable(path: java.nio.file.Path) = java.nio.file.Files.isRegularFile(path) && (windows || java.nio.file.Files.isExecutable(path))
  val named = program.contains('/') || (windows && program.contains('\\'))
  val found = if (named) program.takeIf { runCatching { runnable(Path.of(it)) }.getOrDefault(false) }
  else j3.agents.resolveCommand(program, j3.agents.pathOf(env, windows), windows, pathExt ?: if (windows) System.getenv("PATHEXT") else null)
  return found?.let { SignInStart(listOf(it) + argv.drop(1), env, folder) }
}

/**
 * The start of the sign-in of the agent [agentId] with the installed program that its threads run: the [located] one,
 * else the first on the PATH of [env]. Null when that is missing or gone, and when no sign-in command is confirmed.
 */
fun agentSignIn(agentId: String, env: Map<String, String>, located: String?, folder: String): SignInStart? {
  val program = (j3.agents.findProgram(agentId, env, located) as? j3.agents.ProgramFound.There)?.program ?: return null
  return signInStart(signInArgv(agentId, program.path) ?: return null, j3.agents.programEnv(program, env), folder)
}

/**
 * Waits, on the calling thread, until [running] says the sign-in program has ended, at most [timeoutMs]: the agent is
 * asked again only then, so that its answer is not one of before the sign-in ended. False when it was given up.
 */
fun awaitEnd(running: () -> Boolean, timeoutMs: Long, stepMs: Long): Boolean {
  val until = System.nanoTime() + timeoutMs * 1_000_000
  while (running()) {
    if (System.nanoTime() >= until) return false
    Thread.sleep(stepMs)
  }
  return true
}

/** The logger the platform writes the start of a terminal to: its words, its folder and its environment. */
val TERMINAL_START_LOGGER: String = "#" + org.jetbrains.plugins.terminal.LocalTerminalDirectRunner::class.java.name

/** Held: the log keeps a logger's level only while someone holds the logger. */
private var quietLogger: java.util.logging.Logger? = null

/**
 * The platform writes each terminal's start to the log with its words and the variables of its environment that
 * differ from the app's: for a sign-in, what the user's shell holds. Only warnings of it are kept from now on.
 */
fun quietTerminalStarts() {
  quietLogger = java.util.logging.Logger.getLogger(TERMINAL_START_LOGGER).apply { level = java.util.logging.Level.WARNING }
}

/** What the user does in the tab when the command alone does not sign in. */
fun signInHint(agent: AgentKind): String? = if (agent == AgentKind.CLAUDE) "Claude Code starts in the terminal. Type /login there." else null

/** The tab's title: `Sign in · Codex`. */
fun signInTab(agentName: String): String = "Sign in · " + lineOf(agentName.take(400), 80)

/** What the handshake said of the sign-in: a state, never a name. */
enum class SignedIn { YES, NO, UNKNOWN }

fun signedIn(state: Boolean?): SignedIn = when (state) {
  true -> SignedIn.YES
  false -> SignedIn.NO
  null -> SignedIn.UNKNOWN
}

/** What the row says after the tab closed and the agent was asked again by its handshake: [before] against [now]. */
fun afterSignIn(before: SignedIn, now: SignedIn): String = when (now) {
  SignedIn.YES -> SIGNED_IN
  SignedIn.NO -> if (before == SignedIn.NO) "still not signed in" else NOT_SIGNED_IN
  SignedIn.UNKNOWN -> SIGN_IN_UNCHECKED
}

/** Whether `Try again` stands beside it. */
@Suppress("UNUSED_PARAMETER")
fun offersTryAgain(before: SignedIn, now: SignedIn): Boolean = now == SignedIn.NO

// Settings › Worktrees.

const val WORKTREES_NOTE: String = "Both apply to worktrees made from now on. Existing worktrees and branches stay where they are."
private const val PATH_MAX = 4_096

private fun normal(path: String, windows: Boolean): String? = try {
  if (path.length > PATH_MAX) null
  else if (windows && j3.isWholePath(path, windows = true)) j3.plainPath(path, windows = true)
  else j3.pathForm(Path.of(path).normalize().toString(), windows)
}
catch (_: InvalidPathException) {
  null
}

/**
 * Why [text] cannot be the folder worktrees are made in; null when it can, and for no text (the folder in j3's
 * home). Refused: what is no whole path ([rootProblem]), a folder inside one of the [repositories] (paths of the
 * projects' checkouts) or one of them itself, and a folder j3 cannot write in ([canWrite] is asked for the folder
 * as it would be used; a question that fails is a no). Paths are compared as they are written, with `~` the
 * [home] and `..` taken out: the caller gives real paths where a link matters.
 */
fun worktreeFolderProblem(text: String, home: String, repositories: List<String>, windows: Boolean = j3.agents.ON_WINDOWS, canWrite: (String) -> Boolean): String? {
  val trimmed = j3.pathForm(text.trim(), windows)
  if (trimmed.isEmpty()) return null
  if (trimmed.length > PATH_MAX) return "This is not a path."
  rootProblem(trimmed, windows)?.let { return it }
  val whole = if (trimmed.startsWith("~/")) home.trimEnd('/') + trimmed.substring(1) else trimmed
  val folder = normal(whole, windows)?.takeIf { j3.isWholePath(it, windows) } ?: return "This is not a path."
  for (repository in repositories) {
    val root = normal(repository.trim(), windows)?.takeIf { j3.isWholePath(it, windows) } ?: continue
    if (folder == root || j3.liesInFolder(folder, root)) return "${lineOf(j3.shownFullPath(folder, windows), 300)} is inside the repository ${lineOf(j3.shownFullPath(root, windows), 300)}. Worktrees are made outside every project."
  }
  val writable = try {
    canWrite(folder)
  }
  catch (_: Exception) {
    false
  }
  return if (writable) null else "j3 cannot write in ${lineOf(j3.shownFullPath(folder, windows), 300)}."
}

/**
 * Where [path] really is: the nearest folder of it that is there, as [realOf] finds it through its links, with the
 * rest of the path after it, its `..` taken out first as the folder for worktrees takes them out. A path that is no
 * whole path, or with nothing of it there, stays as written.
 */
fun resolvedFolder(path: String, windows: Boolean = j3.agents.ON_WINDOWS, realOf: (String) -> String?): String {
  if (!j3.isWholePath(path, windows)) return path
  // As worktrees are made there: the dot-dots are taken out first, by how the path is written.
  val written = normal(path, windows) ?: return path
  var at = j3.noEndSlash(written, windows)
  var rest = ""
  while (true) {
    realOf(at)?.let { real -> return j3.noEndSlash(j3.pathForm(real, windows).trimEnd('/') + rest, windows) }
    val cut = at.lastIndexOf('/')
    // No folder is left above: a drive without its slash is another folder, and a share has none.
    if (cut <= 0 || windows && !j3.isWholePath(at.substring(0, cut), windows = true)) return written
    rest = at.substring(cut) + rest
    at = at.substring(0, cut)
  }
}

/** What the field shows: the chosen folder, or the [default] one with the [home] written `~` (`~/.j3/worktrees`). */
fun worktreeFolderShown(text: String?, home: String, default: String): String = text?.trim()?.takeIf { it.isNotEmpty() }?.let { lineOf(it.take(2_000), 500) } ?: shortPath(default, home)

private const val PREFIX_MAX = 100

/** A prefix as a message names it: on one line and cut. */
fun branchPrefixShown(prefix: String): String = lineOf(prefix.take(400), 60)

/**
 * Why [prefix] cannot start the names of thread branches (`j3/` gives `j3/fix-paste`); null when it can. It is
 * held to what git allows at the start of a branch's name, in plain ASCII: no blank, control character or one of
 * `~ ^ : ? * [ \`, no `..`, `//` or `@{`, no `/`, `-` or `.` first, no part between slashes that starts with a
 * `.` or ends in `.lock`, not `@`, `HEAD` or under `refs/`.
 */
fun branchPrefixProblem(prefix: String): String? {
  val text = if (prefix.length > 4 * PREFIX_MAX) prefix.take(4 * PREFIX_MAX) else prefix.trim()
  if (text.isBlank()) return "Give a prefix, for example j3/."
  if (text.length > PREFIX_MAX) return "A prefix has at most $PREFIX_MAX characters."
  val bad = text[0] == '/' || text[0] == '-' || text[0] == '.' || text == "@" || text == "HEAD" || text.startsWith("refs/") || ".." in text || "//" in text || "@{" in text ||
            text.any { it <= ' ' || it > '~' || it in "~^:?*[\\" } ||
            text.split('/').let { parts -> parts.withIndex().any { (k, part) -> part.startsWith(".") || (k < parts.size - 1 && part.endsWith(".lock")) } }
  return if (bad) "A branch cannot start with ${branchPrefixShown(prefix)}." else null
}

const val DEFAULT_BRANCH_PREFIX: String = "j3/"

/** The prefix as it is stored for what the field holds: null for j3's own, or for nothing. */
fun branchPrefixSetting(text: String): String? = text.trim().takeIf { it.isNotEmpty() && it != DEFAULT_BRANCH_PREFIX }

/** The line under the field: what a new thread's branch is called with [prefix]. */
fun branchSample(prefix: String): String = prefix.trim().take(PREFIX_MAX) + "fix-paste"

// The search over the sections.

const val SETTINGS_NO_MATCH: String = "No settings match"
private const val QUERY_MAX = 200
private const val LABEL_READ = 500

/**
 * The [sections] (each with its title, in the list's order) that a search for [query] leaves: every section for a
 * blank query; otherwise those whose title, or one of whose [entries]' labels, holds the query, case aside. The
 * catalogue is given by the caller. A query longer than any label there is finds nothing.
 */
fun <P> sectionsFor(query: String, sections: List<Pair<P, String>>, entries: List<Pair<P, String>>): List<P> {
  if (query.length > 4 * QUERY_MAX) return if (query.isBlank()) sections.map { it.first } else emptyList()
  val asked = query.trim()
  if (asked.isEmpty()) return sections.map { it.first }
  if (asked.length > QUERY_MAX) return emptyList()
  fun holds(label: String): Boolean = label.length >= asked.length && (if (label.length > LABEL_READ) label.take(LABEL_READ) else label).contains(asked, ignoreCase = true)
  val found = HashSet<P>()
  for ((section, label) in entries) if (section !in found && holds(label)) found += section
  return sections.filter { (section, title) -> section in found || holds(title) }.map { it.first }
}

// Quick actions (j3.json): a page that shows and opens, not one that edits.

/**
 * The lines of the page for the project of the thread in front: with no project, where to find them; with no
 * script and no fault, that the project has no `j3.json`; a fault alone; else one line per script, `Name —
 * command`, and ` · runs when a worktree is made` after one that does.
 */
fun quickActionLines(actions: ProjectActions, projectName: String?): List<String> {
  if (projectName == null) return listOf("Open a thread of a project to see its quick actions.")
  actions.problem?.let { return listOf(lineOf(it.take(2_000), 500)) }
  if (actions.scripts.isEmpty()) return listOf("${lineOf(projectName.take(400), 120)} has no j3.json.")
  return actions.scripts.take(200).map { script ->
    lineOf(script.name.take(400), 80) + " — " + lineOf(script.command.take(1_200), 280) + if (script.runOnWorktreeCreate) " · runs when a worktree is made" else ""
  }
}
