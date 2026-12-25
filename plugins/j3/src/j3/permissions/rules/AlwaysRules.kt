package j3.permissions.rules

/** A rule j3 offers to keep for a command: the [pattern] that is stored and matched, and the words the button says ([label]). */
data class AlwaysRule(val pattern: String, val label: String)

/**
 * Programs for which no allow rule is ever offered or honoured: they delete, act as another user, or run a command or a
 * text they are given. These are the programs of [RUNS_TEXT] except `git`, which has its own handling.
 */
private val NO_RULE_PROGRAMS = (RUNS_TEXT - "git") + setOf(
  "rm", "sudo", "doas", "su", "eval", "xargs", "env", "exec", "command", "builtin", "nohup", "time", "timeout", "nice", "watch", "ssh", "find", "parallel", "osascript",
  "source", ".", "trap", "alias", "function", "script", "flock", "chroot", "arch", "busybox", "launchctl", "at",
  // Everything they do is on a service, and what reads there is not told by the first words.
  "hub", "gcloud", "az",
  // They fetch a program and run it.
  "uvx", "bunx", "pnpx",
)

/** Programs that run what they are given only with this subcommand: `uv run pytest` runs `pytest`, `uv pip list` does not. The subcommand may follow options. */
private val NO_RULE_PAIRS = setOf("uv" to "run", "poetry" to "run", "bundle" to "exec", "composer" to "exec", "conda" to "run", "pipx" to "run") +
  listOf("npm", "pnpm", "yarn").flatMap { program -> listOf("exec", "x", "dlx", "create", "init", "innit", "explore").map { program to it } }

/**
 * Programs that work on a service that others see. Of these a rule is kept only for a command that reads, by its group and its verb: `gh issue list*`
 * and not `gh issue*`, which lets `gh issue close` go as well. What is not here is asked for each time.
 */
private val SERVICE_READS: Map<String, Map<String, Set<String>>> = mapOf(
  "gh" to mapOf(
    "issue" to setOf("list", "view", "status"), "pr" to setOf("list", "view", "status", "checks", "diff"), "project" to setOf("list", "view", "item-list", "field-list"), "label" to setOf("list"),
    "repo" to setOf("list", "view"), "run" to setOf("list", "view", "watch"), "workflow" to setOf("list", "view"), "release" to setOf("list", "view"), "cache" to setOf("list"),
    "gist" to setOf("list", "view"), "ruleset" to setOf("list", "view", "check"), "search" to setOf("issues", "prs", "repos", "code", "commits"), "variable" to setOf("list"), "secret" to setOf("list"),
  ),
  "glab" to mapOf(
    "issue" to setOf("list", "view"), "mr" to setOf("list", "view", "diff"), "ci" to setOf("list", "view", "status"), "label" to setOf("list"), "repo" to setOf("list", "view"), "release" to setOf("list", "view"),
  ),
  "aws" to mapOf("s3" to setOf("ls")),
)

private val READ_VERBS = setOf("get", "list", "ls", "show")

/**
 * The second words after which a third says whether the command reads or writes: a rule names all three (`git stash list*`). With a set, only these
 * verbs are kept: the others write to a registry, or change what a later command runs. An empty set keeps none, as the words after it are names.
 */
private val GROUPS: Map<String, Map<String, Set<String>?>> = run {
  val registry = listOf("config", "c", "access", "dist-tag", "dist-tags", "owner", "author", "token", "team", "org", "hook", "profile", "cache", "pkg", "npm").associateWith { READ_VERBS }
  mapOf(
    "git" to mapOf(
      "stash" to null, "remote" to null, "worktree" to null, "submodule" to setOf("status", "summary"), "notes" to null, "bisect" to setOf("log", "view"), "reflog" to null, "config" to READ_VERBS,
      "rerere" to setOf("status", "remaining", "diff"), "multi-pack-index" to setOf("verify"), "commit-graph" to setOf("verify"),
      "lfs" to setOf("ls-files", "status", "env"), "bundle" to null, "maintenance" to null, "sparse-checkout" to null, "branch" to emptySet(), "tag" to emptySet(), "symbolic-ref" to emptySet(),
    ),
    "npm" to registry, "pnpm" to registry, "yarn" to registry,
    "pip" to mapOf("config" to READ_VERBS, "cache" to null), "pip3" to mapOf("config" to READ_VERBS, "cache" to null), "uv" to mapOf("pip" to null, "cache" to null, "python" to null, "tool" to setOf("list", "dir")),
    "poetry" to mapOf("config" to emptySet(), "cache" to null, "source" to null, "env" to null, "self" to null), "composer" to mapOf("config" to emptySet(), "global" to emptySet()), "gem" to mapOf("owner" to emptySet(), "sources" to emptySet()),
    "terraform" to mapOf("state" to null, "workspace" to null), "tofu" to mapOf("state" to null, "workspace" to null), "helm" to mapOf("repo" to null, "plugin" to READ_VERBS, "registry" to emptySet()),
    "brew" to mapOf("services" to null, "bundle" to setOf("check", "list")), "go" to mapOf("mod" to null, "work" to null, "env" to emptySet()), "conda" to mapOf("env" to null, "config" to emptySet()),
  )
}

/** The subcommands of git that send, run other text or tell a password. */
private val GIT_ACTS = setOf("push", "send-email", "send-pack", "http-push", "imap-send", "subtree", "filter-branch", "credential", "hook", "svn", "p4", "clean", "reset")

/** The verbs that may follow [group] of [program] in a rule; null: any. No group: [NOT_GROUPED]. */
private val NOT_GROUPED = setOf("")
private fun verbsAfter(program: String, group: String?): Set<String>? {
  SERVICE_READS[program]?.let { return it[group] ?: emptySet() }
  val groups = GROUPS[program] ?: return NOT_GROUPED
  val key = lowerAscii(group ?: return NOT_GROUPED)
  return if (key in groups) groups.getValue(key) else NOT_GROUPED
}

/** Whether a rule for [program] with [group] after it has to name a third word too. */
private fun grouped(program: String, group: String?): Boolean = verbsAfter(program, group) !== NOT_GROUPED

private fun programWord(word: String): Boolean = word.isNotEmpty() && word != "." && word != ".." && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '.' || it == '+' || it == '-' }

private fun bareWord(word: String): Boolean =
  word.isNotEmpty() && (word[0] in 'a'..'z' || word[0] in 'A'..'Z') && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

/**
 * Whether [command] is one for which no allow rule is ever offered or honoured (ruling 7): it pushes, merges, posts
 * or runs other text — `git push` (and git with options of its own before the subcommand), all of `gh` but what
 * reads ([SERVICE_READS]), `rm`, `sudo`, a shell, `eval`, `xargs`, `env`, an interpreter given code to run
 * (`python -c`, `node -e`), and the other programs that run what they are given. So it is for a group of subcommands
 * with no verb after it that says which one it is ([GROUPS]).
 * The program is told by its last name, whatever its case.
 */
fun noAllowRule(command: String): Boolean {
  // The words as the shell hands them on, without their quotes: `git 'push'` is `git push`.
  val scan = scanShell(command)
  if (!scan.followed || scan.segments.size != 1) return true
  val words = scan.segments[0].words.map { it.text }
  var first = 0
  while (first < words.size && assignment(words[first])) first++
  if (first >= words.size) return true
  val program = lowerAscii(programName(words[first]))
  if (program in NO_RULE_PROGRAMS) return true
  val args = words.subList(first + 1, words.size)
  // The first word is the subcommand. With an option before it, which may take a value (`bundle --path x exec y`), any word may be it.
  // What follows the subcommand is its own: `npm test -- -t init` runs no `npm init`.
  val subcommands = if (args.firstOrNull()?.startsWith("-") == true) args else args.take(1)
  if (subcommands.any { (program to lowerAscii(it)) in NO_RULE_PAIRS }) return true
  // Where the words after the program say what it does, one written with a wildcard may become any of them (`git pus?`).
  if ((program in GROUPS || program in SERVICE_READS || interpreter(program)) && scan.segments[0].words.any { it.wild }) return true
  if (program == "git") {
    val (subcommand, _) = gitCommandAt(words, first)
    if (subcommand != first + 1 || subcommand >= words.size || lowerAscii(words[subcommand]) in GIT_ACTS) return true
    // `rebase --exec` runs a command, and `diff --output=…` / `archive -o …` / `format-patch -o …` write a file.
    if (gitRunsText(scan.segments[0].words, subcommand).isNotEmpty() || args.any { arg ->
        val opt = arg.substringBefore('=')
        (opt.length >= 5 && "--output".startsWith(opt)) || arg == "-o" || (arg.startsWith("-o") && arg.length > 2 && !arg.startsWith("--"))
      }) return true
  }
  // A program with groups of subcommands: one word says too little (`npm*`), and an option before the group hides it.
  if ((program in GROUPS || program in SERVICE_READS) && args.getOrNull(0)?.startsWith("-") != false) return true
  if (grouped(program, args.getOrNull(0))) {
    // An option before the verb, or none at all: it is not told what the command does.
    val verb = args.getOrNull(1)?.takeIf { bareWord(it) } ?: return true
    return verbsAfter(program, args[0])?.let { verb !in it } == true
  }
  if (interpreter(program)) return args.any { inlineFlag(it) }
  return false
}

/**
 * The rule j3 offers to keep for [command]: the program's name (a leading `./` kept: `./ls` is a file, not `ls`), plus the second word when
 * it is a bare word (`gradlew test*`, said `gradlew test`), and the third where the second is a group (`gh issue list*`). Null when no rule is offered: for a command that is not
 * plain ([isPlainCommand]), for one of [noAllowRule], for one that sets a variable first, and for a program
 * written with a path or in quotes (a rule names a program, not a file somewhere).
 */
fun alwaysRule(command: String): AlwaysRule? {
  val words = ruleWords(command) ?: return null
  if (!programWord(words[0].removePrefix("./")) || noAllowRule(command)) return null
  val second = words.getOrNull(1)?.takeIf { bareWord(it) }
  val third = words.getOrNull(2)?.takeIf { second != null && grouped(ruleProgram(words[0]), second) }
  val label = listOfNotNull(words[0], second, third).joinToString(" ")
  val pattern = "$label*"
  return if (isAllowPattern(pattern)) AlwaysRule(pattern, label) else null
}

/** The words of the plain [command] as the shell hands them on: `git 'stash' list` is `git stash list`. Null for another one, and for a program in quotes. */
private fun ruleWords(command: String): List<String>? {
  if (!isPlainCommand(command)) return null
  val words = scanShell(command).segments.singleOrNull()?.words?.map { it.text }?.takeIf { it.isNotEmpty() } ?: return null
  return words.takeIf { it[0] == squeezed(command).substringBefore(' ') }
}

/** The name by which the program of a rule's first [word] is known here. */
private fun ruleProgram(word: String): String = lowerAscii(programName(word))

/**
 * Whether [pattern] has the shape of a rule j3 writes. It is a program's name, with a `./` before it or not.
 * At most one bare word follows, or two after a group of subcommands, and a `*` ends it.
 */
fun isAllowPattern(pattern: String): Boolean {
  if (pattern.length < 2 || pattern.length > RULE_CHARS_MAX || !pattern.endsWith("*")) return false
  val words = pattern.substring(0, pattern.length - 1).split(' ')
  if (words.size > 3 || !programWord(words[0].removePrefix("./")) || !words.drop(1).all(::bareWord)) return false
  return words.size < 3 || grouped(ruleProgram(words[0]), words[1])
}

/** Whether [pattern] has the shape of a rule j3 writes, for a command for which j3 keeps no rule any more ([noAllowRule]). */
fun noAllowRulePattern(pattern: String): Boolean = isAllowPattern(pattern) && noAllowRule(pattern.dropLast(1))

/**
 * Whether the allow rule [pattern] covers [command]: the command is the rule's words, or goes on after them with a
 * blank (`ls*` covers `ls -la`, not `lsof`). Case kept. A rule for `ls` does not cover `./ls`, a file of that name. A pattern of another shape than j3 writes covers nothing.
 * A rule that says less than the group and the verb of a command that has them (`gh issue*`, `npm*` for `npm config set`) is of an
 * earlier j3 and too wide: it does not cover it. The caller asks only for a command [alwaysRule] gives a rule for.
 */
fun allowCovers(pattern: String, command: String): Boolean {
  if (!isAllowPattern(pattern)) return false
  val words = pattern.substring(0, pattern.length - 1).split(' ')
  val said = ruleWords(command) ?: return false
  if (grouped(ruleProgram(said[0]), said.getOrNull(1)) && words.size < 3) return false
  return said.take(words.size) == words
}
