package j3.agents

import j3.agents.acp.ProcessAgentConnection
import j3.permissions.PermissionMode
import j3.settings.CustomAgent
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path

/**
 * [text] split into a program and its arguments, the way a shell splits a line: blanks part the words, single
 * quotes keep everything as it stands, double quotes keep blanks, and a backslash keeps the next character.
 * Nothing is expanded and nothing is run: `$HOME`, `~`, `*`, `;` and `|` stay as they are typed.
 * Null when a quote is not closed or the line ends on a backslash.
 *
 * With [windows] the line is read by the rule of the programs there ([windowsWords]): `C:\Tools\agent.exe` is a path.
 */
fun parseCommandLine(text: String, windows: Boolean = ON_WINDOWS): List<String>? {
  if (windows) return windowsWords(text)
  val words = ArrayList<String>()
  val word = StringBuilder()
  var inWord = false
  var i = 0
  while (i < text.length) {
    val c = text[i]
    when {
      c == '\'' -> {
        val end = text.indexOf('\'', i + 1)
        if (end < 0) return null
        word.append(text, i + 1, end)
        inWord = true
        i = end
      }
      c == '"' -> {
        inWord = true
        i++
        while (true) {
          if (i >= text.length) return null
          val d = text[i]
          if (d == '"') break
          if (d == '\\') {
            if (i + 1 >= text.length) return null
            val next = text[i + 1]
            // As in a shell: inside double quotes a backslash only takes the meaning from these.
            if (next == '"' || next == '\\' || next == '$' || next == '`') word.append(next) else word.append('\\').append(next)
            i += 2
            continue
          }
          word.append(d)
          i++
        }
      }
      c == '\\' -> {
        if (i + 1 >= text.length) return null
        word.append(text[i + 1])
        inWord = true
        i++
      }
      c.isWhitespace() -> if (inWord) {
        words += word.toString()
        word.setLength(0)
        inWord = false
      }
      else -> {
        word.append(c)
        inWord = true
      }
    }
    i++
  }
  if (inWord) words += word.toString()
  return words
}

/**
 * [text] split as programs of Windows split their line: blanks part the words, double quotes keep blanks, and a
 * backslash is a backslash. Only before a double quote it counts: two are one, and one keeps the quote as a sign.
 * Single quotes keep everything too, but only from the start of a word: a folder there may be called `O'Brien`.
 * Null when a quote is not closed.
 */
private fun windowsWords(text: String): List<String>? {
  val words = ArrayList<String>()
  var word: StringBuilder? = null
  var quoted = false
  var i = 0
  while (i < text.length) {
    val c = text[i]
    if (c == '\\') {
      var end = i
      while (end < text.length && text[end] == '\\') end++
      val count = end - i
      val beforeQuote = end < text.length && text[end] == '"'
      word = (word ?: StringBuilder()).append("\\".repeat(if (beforeQuote) count / 2 else count))
      i = end
      if (beforeQuote && count % 2 == 1) {
        word.append('"')
        i++
      }
      continue
    }
    when {
      c == '"' -> {
        word = word ?: StringBuilder()
        quoted = !quoted
      }
      quoted -> word!!.append(c)
      c == '\'' && word == null -> {
        val end = text.indexOf('\'', i + 1)
        if (end < 0) return null
        word = StringBuilder(text.substring(i + 1, end))
        i = end
      }
      c.isWhitespace() -> {
        word?.let { words += it.toString() }
        word = null
      }
      else -> word = (word ?: StringBuilder()).append(c)
    }
    i++
  }
  if (quoted) return null
  word?.let { words += it.toString() }
  return words
}

/** A name that says its value is a key or a token: `OPENAI_API_KEY`, `--auth-token`, `password`. */
private val SECRET_NAME = Regex("(?i)(api[_-]?key|token|secret|password|passwd)$")

private const val NO_SECRETS = "j3 does not keep keys or tokens. Set it in your shell's environment and leave it out of the command."

/**
 * Why an agent with this [name] and [command] is not kept or started, as a sentence for the user; null when
 * nothing is wrong. A command that carries a key or a token is refused: j3 would write it into its settings.
 */
fun customAgentProblem(name: String, command: List<String>, windows: Boolean = ON_WINDOWS): String? {
  if (name.isBlank()) return "Give the agent a name."
  // The first word as it was typed: with a blank at its end it is another program.
  val program = command.firstOrNull().orEmpty()
  if (program.isBlank()) return "Give the command that starts the agent."
  // A path that is not whole is looked for from the folder the agent starts in: the thread's, where a repository
  // could bring a program of that name along.
  val hasFolder = '/' in program || windows && program.any { it == '\\' || it == ':' }
  if (hasFolder && !j3.isWholePath(program, windows)) return "Give the program by its name or with its full path: $program would be looked for in each thread's folder."
  if (carriesSecret(command)) return NO_SECRETS
  return null
}

/** A header that signs a request in, `Authorization: …`. The first group is what follows the name. */
private val SIGN_IN_HEADER = Regex("(?i)\\bauthorization\\s*[:=]\\s*(.*)$")

/** The word before the token of a sign-in header: `Bearer <token>`. */
private val SIGN_IN_SCHEME = Regex("(?i)^(bearer|basic|token)\\s+")

/** A token after `Bearer`, anywhere in a word. The first group is the token. */
private val BEARER = Regex("(?i)\\bbearer\\s+(\\S+)")

/** A header with a value, `Name: value`. The groups are the name and the value. */
private val HEADER = Regex("^\\s*([A-Za-z0-9_-]+)\\s*:\\s*(\\S.*)$")

/** A header's name that says its value is a key: `X-API-Key`, `x-auth-token`, `Cookie`. */
private val SECRET_HEADER = Regex("(?i)(api[_-]?key|token|secret|password|passwd|cookie)$")

/** The name of a variable and nothing beside it: `$NAME`, `${NAME}`. It holds no key; the environment does. */
private val VARIABLE = Regex("\\$(\\{[A-Za-z_][A-Za-z0-9_]*\\}|[A-Za-z_][A-Za-z0-9_]*)")

/** The shells that take a script as a word of the command, after `-c`. */
private val SHELLS = setOf("sh", "bash", "zsh", "dash", "ksh", "fish", "cmd", "powershell", "pwsh")

/** The flags a script follows: `-c`, also among other letters as in `-lc` and `-cl`; `-Command` and, of Windows' `cmd`, `/c` and `/k`. */
private val SCRIPT_FLAG = Regex("-[A-Za-z]*c[A-Za-z]*|(?i:-command|/[ck])")

/** The name of the program that [word] starts, without its folder and the `.exe` of Windows. */
private fun programName(word: String): String = word.substringAfterLast('/').substringAfterLast('\\').lowercase().removeSuffix(".exe")

/** How deep a script inside a script is looked into. */
private const val SCRIPT_DEPTH = 4

/**
 * Whether [command] carries a key or a token, as far as j3 can tell by the names in it: a word `NAME=value` or a
 * flag `--name value` whose name ends in a word such as `api-key`, `token` or `password`, a header of such a name,
 * and a sign-in header. The script a shell is given after `-c` is looked into in the same way. The name of a
 * variable in the place of a value, as in `--api-key "$MY_KEY"`, is no key.
 *
 * The check goes by names. It cannot find a key that nothing names.
 */
fun carriesSecret(command: List<String>): Boolean = secretValues(command).isNotEmpty()

/**
 * The values in [command] that [carriesSecret] takes for a key or a token: what stands behind each name it goes
 * by. They are keys. Whoever asks holds them no longer than it takes to compare with them, and writes them nowhere.
 */
internal fun secretValues(command: List<String>): List<String> = secretValues(command, SCRIPT_DEPTH)

private fun secretValues(command: List<String>, depth: Int): List<String> {
  val scripts = if (depth == 0) emptyList() else inlineScripts(command)
  // A script is looked into as the words it is made of, and not as the one word it is here.
  return namedSecrets(command.mapIndexed { n, word -> if (n in scripts) "" else word }) + scripts.flatMap { secretValues(scriptWords(command[it]), depth - 1) }
}

/** Whether [value] is a value of its own and not only the name of a variable. */
private fun isLiteral(value: String): Boolean = value.isNotBlank() && !VARIABLE.matches(value.trim())

private fun namedSecrets(command: List<String>): List<String> = command.withIndex().flatMap { (n, word) ->
  val named = word.substringBefore('=')
  val valueHere = word.substringAfter('=').takeIf { '=' in word && isLiteral(it) }
  val valueNext = command.getOrNull(n + 1)?.takeIf { '=' !in word && word.startsWith("-") && isLiteral(it) }
  // A header is a word of its own, or the value of a flag: `--header=Name: value`.
  val header = HEADER.find(if (word.startsWith("-") && '=' in word) word.substringAfter('=') else word)
  val signIn = SIGN_IN_HEADER.find(word)?.groupValues?.get(1)?.replace(SIGN_IN_SCHEME, "")
  listOfNotNull(
    valueHere.takeIf { SECRET_NAME.containsMatchIn(named) },
    valueNext.takeIf { SECRET_NAME.containsMatchIn(named) },
    signIn?.takeIf { isLiteral(it) },
    header?.takeIf { SECRET_HEADER.containsMatchIn(it.groupValues[1]) && isLiteral(it.groupValues[2]) }?.groupValues?.get(2),
  ) + BEARER.findAll(word).map { it.groupValues[1] }.filter { isLiteral(it) }
}

/**
 * Where the scripts are that [command] hands to a shell: for each shell in it, also behind `env` or `exec`, the word after the
 * first flag with a `c` in it. The words between, such as `-o pipefail`, are passed over.
 */
private fun inlineScripts(command: List<String>): List<Int> = command.indices.filter { programName(command[it]) in SHELLS }.mapNotNull { shell ->
  val flag = (shell + 1 until command.size).firstOrNull { SCRIPT_FLAG.matches(command[it]) } ?: return@mapNotNull null
  (flag + 1).takeIf { it < command.size }
}

/**
 * The words of a shell [script]. What parts two commands outside quotes (`;`, `&`, `|`, brackets, a new line)
 * parts two words here: `A=1;KEY=x` is two words. A script with a quote that is not closed is parted at every such mark.
 */
private fun scriptWords(script: String): List<String> {
  val parted = StringBuilder()
  var quote: Char? = null
  var i = 0
  while (i < script.length) {
    val c = script[i]
    when {
      // The shell takes a backslash at the end of a line away with the end of the line: what stands on both sides is one word.
      c == '\\' && quote != '\'' && i + 1 < script.length && script[i + 1] == '\n' -> i++
      c == '\\' && quote != '\'' && i + 1 < script.length -> {
        parted.append(c).append(script[i + 1])
        i++
      }
      quote != null -> {
        if (c == quote) quote = null
        parted.append(c)
      }
      c == '\'' || c == '"' -> {
        quote = c
        parted.append(c)
      }
      c in ";&|()\n" -> parted.append(' ')
      else -> parted.append(c)
    }
    i++
  }
  return parseCommandLine(parted.toString(), windows = false) ?: script.split(Regex("[\\s;&|()]+")).filter { it.isNotEmpty() }
}

private const val CUSTOM = "custom:"

/** An id for a new agent called [name] that none of [taken] has. Every id of a custom agent starts with `custom:`. */
fun customAgentId(name: String, taken: Set<String>): String {
  val base = CUSTOM + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-').ifEmpty { "agent" }
  if (base !in taken) return base
  var n = 2
  while ("$base-$n" in taken) n++
  return "$base-$n"
}

/**
 * The agent's own mode for each j3 permission mode, for an agent j3 knows only by the modes its session
 * [reported]: a mode counts when its id is the one a known agent uses for the same thing.
 */
fun customModeIds(reported: List<String>): Map<PermissionMode, String> {
  val names = listOf(
    PermissionMode.PLAN to listOf("plan"),
    PermissionMode.SUPERVISED to listOf("default", "ask"),
    PermissionMode.AUTO_ACCEPT_EDITS to listOf("acceptEdits", "accept-edits"),
    PermissionMode.AUTO to listOf("auto"),
    PermissionMode.FULL_ACCESS to listOf("bypassPermissions", "full"),
  )
  return names.mapNotNull { (mode, ids) -> ids.firstOrNull { it in reported }?.let { mode to it } }.toMap()
}

/** What a thread says when its agent is not among the agents j3 knows. */
fun missingAgentNotice(agentId: String): String = "This thread's agent \"$agentId\" is not set up on this machine"

/**
 * Stands in for the agent [id] that j3 does not know: it answers nothing and says so. [find] is asked each time a
 * thread wants to talk: an agent that was set up meanwhile answers.
 */
fun missingAgent(id: String, find: () -> AgentDefinition?): AgentDefinition = AgentDefinition(id, id, learnsModes = true) { scope ->
  find()?.connect?.invoke(scope) ?: throw AgentNotSetUp(missingAgentNotice(id))
}

/** How long an agent the user added may take to open its session. */
const val CUSTOM_START_MS = 60_000L

/**
 * The program of [command] as a full path: as given when it is one, else the first program of that name on the
 * `PATH` of [env]. Never a path from the folder the agent starts in. Fails with why not, for the user.
 */
private fun programOf(command: List<String>, env: Map<String, String>): String {
  val program = command.first()
  if (j3.isWholePath(program)) {
    if (!Files.exists(Path.of(program))) throw AgentStartProblem("$program was not found.")
    return program
  }
  return resolveCommand(program, env["PATH"]) ?: throw AgentStartProblem("$program was not found on your PATH.")
}

/**
 * The agent [agent] of the user. Its program is started only when a thread talks to it, without a shell, in the
 * environment [env]: the one of the user's login shell. It has j3's Supervised mode alone until a session of it
 * reports its modes.
 */
fun customDefinition(
  agent: CustomAgent, env: () -> Map<String, String> = { agentEnv() }, startLimitMs: Long = CUSTOM_START_MS,
): AgentDefinition {
  fun command(env: Map<String, String>): List<String> {
    try {
      customAgentProblem(agent.name, agent.command)?.let { throw AgentStartProblem(it) }
      return listOf(programOf(agent.command, env)) + agent.command.drop(1)
    }
    catch (e: IllegalStateException) {
      throw AgentStartProblem("Could not start ${agent.name}: ${e.message}")
    }
  }
  return AgentDefinition(
    agent.id, agent.name, learnsModes = true, custom = agent,
    // Looked for and never started: the program of the user runs only for a thread.
    // What is wrong with the command is said first: a command that carries a key is not repeated in the answer.
    probe = ProbeWay.Program {
      customAgentProblem(agent.name, agent.command) ?: try { programOf(agent.command, env()).let { null } } catch (e: IllegalStateException) { e.message }
    },
  ) { scope ->
    // The program is looked for, and started, with whole folders only on its PATH: never from the thread's folder.
    val now = withWholePath(env())
    customStartLimit(ProcessAgentConnection(scope, now) { _, _ -> command(now) }, agent.name, startLimitMs)
  }
}

/** [connection] of the agent [name], which j3 starts by its own command, with the limit [limitMs] on its start. */
internal fun customStartLimit(connection: AgentConnection, name: String, limitMs: Long = CUSTOM_START_MS): AgentConnection =
  StartLimit(connection, limitMs, "$name did not answer as an agent does within ${limitMs / 1000} s. Check its command in Settings.")

/** The time [limitMs] of a start, for the user. */
internal fun startTime(limitMs: Long): String = if (limitMs >= 600_000 && limitMs % 60_000 == 0L) "${limitMs / 60_000} min" else "${limitMs / 1000} s"

/**
 * [delegate] with a limit of [limitMs] on its start: a program that is no agent answers nothing, and the thread must
 * not wait for it. A start over the limit fails with [tooLong]. With [from], the limit counts from its completion:
 * what comes before it, as a first download, is not counted. A start in which [from] never completes has no limit.
 * The limit is asked for once it counts, and [tooLong] is told it.
 */
internal class StartLimit(
  internal val delegate: AgentConnection, private val limit: () -> Long, private val tooLong: (limitMs: Long) -> String, private val from: Deferred<Unit>? = null,
) : AgentConnection by delegate {
  constructor(delegate: AgentConnection, limitMs: Long, tooLong: String, from: Deferred<Unit>? = null) : this(delegate, { limitMs }, { tooLong }, from)

  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo = start(cwd, resumeSessionId, onStatus, null)

  // Both forms of the start are limited: a delegated one would wait for ever on a program that answers nothing.
  override suspend fun start(
    cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit, tools: j3.agents.AgentTools?,
  ): SessionInfo = coroutineScope {
    val started = async {
      if (tools == null) delegate.start(cwd, resumeSessionId, onStatus) else delegate.start(cwd, resumeSessionId, onStatus, tools)
    }
    if (from != null) {
      select {
        started.onJoin {}
        from.onJoin {}
      }
    }
    val limitMs = limit()
    withTimeoutOrNull(limitMs) { started.await() } ?: run {
      started.cancel()
      delegate.close()
      throw StartTooLong(tooLong(limitMs), startTime(limitMs))
    }
  }
}

/**
 * [builtIn] and then the agents of the user, [custom]. An agent of the user never has the id of a built-in one:
 * its id starts with `custom:`, given to it here when it has none. Of two with one id the first counts. An entry
 * without an id, a name or a command is no agent. An agent that is in [before] unchanged stays the one it was.
 * The modes an agent reports belong to its session, and are not kept here.
 */
internal fun mergedAgents(builtIn: List<AgentDefinition>, custom: List<CustomAgent>, before: List<AgentDefinition>, env: () -> Map<String, String>): List<AgentDefinition> {
  val merged = ArrayList(builtIn)
  val taken = HashSet<String>()
  for (entry in custom) {
    val own = entry.id.trim().removePrefix(CUSTOM)
    if (own.isBlank() || entry.name.isBlank() || entry.command.isEmpty()) continue
    val agent = entry.copy(id = CUSTOM + own, name = entry.name.trim())
    if (!taken.add(agent.id)) continue
    // A catalogue agent's own command: that agent, listed once ([mergedAliases]).
    if (mergedWith(agent)?.id?.let { same -> builtIn.any { it.id == same } } == true) continue
    merged += before.firstOrNull { it.custom == agent } ?: customDefinition(agent, env)
  }
  return merged
}


/**
 * The agents of [custom] whose command is that of a catalogue agent among [builtIn] ([asBuiltIn]): by the id each is
 * set up with (`custom:` before its own id), the catalogue agent's id. Such an agent is that agent: it is not set
 * up twice, and a thread made with it goes on with the catalogue's.
 */
internal fun mergedAliases(builtIn: List<AgentDefinition>, custom: List<CustomAgent>): Map<String, String> {
  val ids = builtIn.map { it.id }.toSet()
  val out = LinkedHashMap<String, String>()
  for (entry in custom) {
    val own = entry.id.trim().removePrefix(CUSTOM)
    if (own.isBlank() || entry.name.isBlank() || entry.command.isEmpty()) continue
    val same = mergedWith(entry)?.id?.takeIf { it in ids } ?: continue
    out.putIfAbsent(CUSTOM + own, same)
  }
  return out
}

/**
 * The catalogue agent that the user's [agent] is, so that it is listed and run once ([asBuiltIn]): only for a command
 * that names its program as the catalogue does, by its name alone. A program the user gave by its path is the user's
 * own choice of program and stays an agent of its own.
 */
fun mergedWith(agent: CustomAgent): AgentCatalogEntry? = if ('/' in agent.command.firstOrNull().orEmpty()) null else asBuiltIn(agent, AGENT_CATALOG)
