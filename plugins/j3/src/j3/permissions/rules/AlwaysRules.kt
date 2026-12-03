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
)

/** Programs that run what they are given only with this subcommand: `uv run pytest` runs `pytest`, `uv pip list` does not. The subcommand may follow options. */
private val NO_RULE_PAIRS = setOf("uv" to "run", "poetry" to "run", "bundle" to "exec", "npm" to "exec", "pnpm" to "exec", "yarn" to "exec")

/** The subcommands of `gh pr` that post or change a pull request. */
private val GH_PR_ACTS = setOf("create", "merge", "comment", "review", "close")

private fun programWord(word: String): Boolean = word.isNotEmpty() && word != "." && word != ".." && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '.' || it == '+' || it == '-' }

private fun bareWord(word: String): Boolean =
  word.isNotEmpty() && (word[0] in 'a'..'z' || word[0] in 'A'..'Z') && word.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

/**
 * Whether [command] is one for which no allow rule is ever offered or honoured (ruling 7): it pushes, merges, posts
 * or runs other text — `git push` (and git with options of its own before the subcommand), `gh pr
 * create|merge|comment|review|close`, `gh api`, `gh release`, `rm`, `sudo`, a shell, `eval`, `xargs`, `env`, an
 * interpreter given code to run (`python -c`, `node -e`), and the other programs that run what they are given.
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
  // An option may come before the subcommand and may take a value (`npm --prefix x exec y`): any word that is the subcommand counts.
  if (args.any { (program to lowerAscii(it)) in NO_RULE_PAIRS }) return true
  // Where the words after the program say what it does, one written with a wildcard may become any of them (`git pus?`).
  if ((program == "git" || program == "gh" || interpreter(program)) && scan.segments[0].words.any { it.wild }) return true
  if (program == "git") {
    val (subcommand, _) = gitCommandAt(words, first)
    return subcommand != first + 1 || lowerAscii(words.getOrElse(subcommand) { "" }) == "push"
  }
  if (program == "gh") {
    // With an option before the subcommand it is not told which it is.
    if (args.take(2).any { it.startsWith("-") }) return true
    val group = args.getOrNull(0)
    return group == "api" || group == "release" || (group == "pr" && args.getOrNull(1) in GH_PR_ACTS)
  }
  if (interpreter(program)) return args.any { inlineFlag(it) }
  return false
}

/**
 * The rule j3 offers to keep for [command]: the program's name (a leading `./` kept: `./ls` is a file, not `ls`), plus the second word when
 * it is a bare word (`gradlew test*`, said `gradlew test`). Null when no rule is offered: for a command that is not
 * plain ([isPlainCommand]), for one of [noAllowRule], for one that sets a variable first, and for a program
 * written with a path or in quotes (a rule names a program, not a file somewhere).
 */
fun alwaysRule(command: String): AlwaysRule? {
  if (!isPlainCommand(command)) return null
  val words = squeezed(command).split(' ')
  if (!programWord(words[0].removePrefix("./")) || noAllowRule(command)) return null
  val second = words.getOrNull(1)?.takeIf { bareWord(it) }
  val label = if (second == null) words[0] else "${words[0]} $second"
  if (label.length + 1 > RULE_CHARS_MAX) return null
  return AlwaysRule("$label*", label)
}

/**
 * Whether [pattern] has the shape of a rule j3 writes. It is a program's name, with a `./` before it or not.
 * At most one bare word follows, and a `*` ends it.
 */
fun isAllowPattern(pattern: String): Boolean {
  if (pattern.length < 2 || pattern.length > RULE_CHARS_MAX || !pattern.endsWith("*")) return false
  val words = pattern.substring(0, pattern.length - 1).split(' ')
  return words.size <= 2 && programWord(words[0].removePrefix("./")) && (words.size == 1 || bareWord(words[1]))
}

/** Whether [pattern] has the shape of a rule j3 writes, for a command for which j3 keeps no rule any more ([noAllowRule]). */
fun noAllowRulePattern(pattern: String): Boolean = isAllowPattern(pattern) && noAllowRule(pattern.dropLast(1))

/**
 * Whether the allow rule [pattern] covers [command]: the command is the rule's words, or goes on after them with a
 * blank (`ls*` covers `ls -la`, not `lsof`). Case kept. A rule for `ls` does not cover `./ls`, a file of that name. A pattern of another shape than j3 writes covers nothing.
 * The caller asks only for a command [alwaysRule] gives a rule for.
 */
fun allowCovers(pattern: String, command: String): Boolean {
  if (!isAllowPattern(pattern)) return false
  val words = pattern.substring(0, pattern.length - 1)
  val text = squeezed(command)
  return text == words || text.startsWith("$words ")
}
