package j3.permissions.rules

import j3.code.jsonObjectOnce

/**
 * A project's own rules for the commands an agent asks to run, from its `j3.json`: patterns that are never run
 * ([never]) and patterns that are always asked ([ask]). [problem] is what the user is told when the file says
 * something that is not taken as written; the rules that could be read still hold, and where a rule may have been
 * lost every command is asked (`*` in [ask]).
 */
data class ProjectRules(val never: List<String>, val ask: List<String>, val problem: String?)

/** What the rules say of one request. The rule is the pattern as the project wrote it; an empty one means no single pattern: the command could not be followed. */
sealed interface RuleVerdict {
  data class Never(val rule: String) : RuleVerdict
  data class Ask(val rule: String) : RuleVerdict
  data class Allow(val rule: String) : RuleVerdict
  data object None : RuleVerdict
}

const val RULES_MAX: Int = 100
const val RULE_CHARS_MAX: Int = 200
private const val J3_JSON_CHARS_MAX = 1_000_000
private const val EVERYTHING = "*"

const val ALLOW_IN_J3_JSON: String = "j3.json has an allow list. j3 keeps allow rules outside the repository and ignores this one."
const val J3_JSON_UNREADABLE: String = "j3.json cannot be read, so every command is asked."
const val J3_JSON_RULES_ODD: String = "j3.json has rules that are not read (each is a text of at most 200 characters, at most 100 of them), so every command is asked."

private fun blank(c: Char): Boolean = c == ' ' || c == '\t'

/** [text] trimmed, with every run of blanks made one. */
internal fun squeezed(text: String): String {
  val out = StringBuilder(text.length)
  var gap = false
  for (c in text) {
    if (blank(c)) gap = true
    else {
      if (gap && out.isNotEmpty()) out.append(' ')
      gap = false
      out.append(c)
    }
  }
  return out.toString()
}

/**
 * The `never` and `ask` rules of a `j3.json` given as text ([j3Json]; null when the project has no such file: no
 * rules). At most [RULES_MAX] patterns of [RULE_CHARS_MAX] characters each. A file that is no JSON object, is over
 * 1 MB, names a key twice, or states a rule in a way that is not read never loosens anything: every command is then asked. An `allow`
 * key is ignored and reported: `j3.json` is checked in, and a cloned repository must not approve commands here.
 */
fun projectRules(j3Json: String?): ProjectRules {
  if (j3Json == null) return ProjectRules(emptyList(), emptyList(), null)
  val root = (if (j3Json.length > J3_JSON_CHARS_MAX) null else jsonObjectOnce(j3Json)) ?: return ProjectRules(emptyList(), listOf(EVERYTHING), J3_JSON_UNREADABLE)
  var odd = false
  fun patterns(key: String): List<String> {
    if (!root.containsKey(key)) return emptyList()
    val list = root[key] as? List<*>
    if (list == null) {
      odd = true
      return emptyList()
    }
    val out = ArrayList<String>()
    for (item in list) {
      val pattern = (item as? String)?.let { if (it.length > RULE_CHARS_MAX || it.any { c -> (c.isISOControl() && c != '\t') || c == ' ' || c == ' ' }) null else squeezed(it) }
      if (pattern.isNullOrEmpty() || out.size >= RULES_MAX) odd = true
      else if (pattern !in out) out += pattern
    }
    return out
  }
  val never = patterns("never")
  var ask = patterns("ask")
  if (odd && EVERYTHING !in ask) ask = ask + EVERYTHING
  val problem = if (odd) J3_JSON_RULES_ODD else if (root.containsKey("allow")) ALLOW_IN_J3_JSON else null
  return ProjectRules(never, ask, problem)
}

/**
 * The parts of a command line between `&&`, `||`, `;`, `|`, `&` and line breaks that stand outside quotes: each
 * trimmed, with runs of blanks outside quotes made one, otherwise as written. For showing a command in parts; the
 * rules are matched by [ruleVerdict], which also looks into substitutions and brackets.
 */
fun commandSegments(command: String): List<String> {
  val out = ArrayList<String>()
  val part = StringBuilder()
  var quote = 0.toChar()
  var gap = false
  fun end() {
    if (part.isNotEmpty()) out += part.toString()
    part.setLength(0)
    gap = false
  }
  var i = 0
  val n = command.length
  while (i < n) {
    val c = command[i]
    if (quote != 0.toChar()) {
      part.append(c)
      if (c == '\\' && quote == '"' && i + 1 < n) part.append(command[++i])
      else if (c == quote) quote = 0.toChar()
    }
    else when {
      c == '\n' || c == '\r' || c == ';' || c == '|' || c == '&' -> end()
      blank(c) -> gap = true
      else -> {
        if (gap && part.isNotEmpty()) part.append(' ')
        gap = false
        part.append(c)
        if (c == '\'' || c == '"') quote = c
        else if (c == '\\' && i + 1 < n) part.append(command[++i])
      }
    }
    i++
  }
  end()
  return out
}

private const val PLAIN_MAX = 20_000

/**
 * Whether [command] is one plain command, the only kind an allow rule covers: nowhere in it, quoted or not, a
 * `;` `&` `|` `<` `>` `$` backtick `(` `)` `{` `}`, a backslash or a line break; only the printable characters of
 * ASCII (so no space that only looks like one); its quotes closed; not empty and not over 20,000 characters.
 */
fun isPlainCommand(command: String): Boolean {
  if (command.length > PLAIN_MAX) return false
  var quote = 0.toChar()
  var some = false
  for (c in command) {
    if (c < ' ' || c > '~') return false
    when (c) {
      ';', '&', '|', '<', '>', '$', '`', '(', ')', '{', '}', '\\' -> return false
      '"', '\'' -> quote = if (quote == 0.toChar()) c else if (quote == c) 0.toChar() else quote
    }
    if (c != ' ') some = true
  }
  return some && quote == 0.toChar()
}

internal fun assignment(word: String): Boolean {
  val at = word.indexOf('=')
  if (at <= 0) return false
  for (k in 0 until at) {
    val c = word[k]
    if (!(c == '_' || c in 'a'..'z' || c in 'A'..'Z' || (k > 0 && c in '0'..'9'))) return false
  }
  return true
}

/**
 * Whether [pattern] names all of [segment]: `*` is any run of characters, everything else literal, case kept.
 * Blanks of the segment are made one, and its leading `NAME=value` words and a leading `./` of the program are
 * dropped first. With a [home] folder, a `~` or `$HOME` that starts a word of either is that folder, so that
 * `rm -rf ~/.j3*` names `rm -rf /Users/x/.j3` and the other way round.
 */
fun ruleMatches(pattern: String, segment: String, home: String? = null): Boolean {
  if (pattern.isEmpty()) return false
  var text = squeezed(segment)
  var at = 0
  while (true) {
    val space = text.indexOf(' ', at)
    if (space > at && assignment(text.substring(at, space))) at = space + 1 else break
  }
  text = text.substring(at).removePrefix("./")
  if (starMatches(pattern, text)) return true
  val folder = homePath(home) ?: return false
  return starMatches(withHome(pattern, folder), withHome(text, folder))
}

private val BACKSLASHES = Regex("\\\\+")
private val WORD = Regex("\\S+")

/** The drive of a path as a Unix shell on Windows writes it, `/c/work`, at the start of a word. */
private val SHELL_DRIVE = Regex("(^|[\\s\"'=])/([A-Za-z])(?=/)")

/**
 * [text] with the paths of Windows in one form to compare them: `C:\work`, `/c/Work` and `c:/work` are all `c:/work`.
 * Capitals change only in a word with a slash, for `-d` and `-D` are two flags. Only for a rule that refuses or asks:
 * it finds more than the text says, never less.
 */
private fun onePathForm(text: String): String =
  text.replace(BACKSLASHES, "/").replace(SHELL_DRIVE, "$1$2:").replace(WORD) { if ('/' in it.value) it.value.lowercase() else it.value }

/** How many words of one part of a command are tried as the start of a command: a program that runs another takes few words before it. */
private const val STARTS_MAX = 256

/** A command with wildcards longer than this is not compared: it is asked. */
private const val WILD_MAX = 2_000
private const val NESTED_MAX = 3
private const val TRIED_MAX = 200_000

/** More comparing than this for one command is not done: the command is asked. */
private const val WORK_MAX = 40_000_000L

internal val SHELLS: Set<String> = setOf("sh", "bash", "zsh", "dash", "ksh", "fish", "csh", "tcsh", "ash")

/** Programs that run a text they are given as one word: the word is read as a command line. */
internal val RUNS_TEXT = SHELLS + setOf("eval", "alias", "env", "su", "sudo", "doas", "ssh", "watch", "xargs", "script", "nix-shell", "nix", "docker", "podman", "kubectl", "tmux", "screen", "trap",
                                       "timeout", "nohup", "exec", "command", "time", "flock", "osascript", "launchctl", "at", "parallel", "find", "make", "npx", "busybox", "chroot", "arch")

/** Programs that run text j3 does not read (another language's, or what comes on their input). */
internal val INTERPRETERS: Set<String> = setOf("python", "python2", "python3", "node", "nodejs", "deno", "bun", "perl", "ruby", "php", "lua", "osascript", "awk", "gawk", "tclsh", "expect", "swift", "groovy", "jshell")
private val INLINE_CODE = setOf("-c", "-e", "-E", "-r", "-p", "--eval", "--print", "--execute", "-")
/** Whether an interpreter's argument may carry code to run: `-c`, `-e` and their like, alone, with other letters, or with the code attached (`-c'…'`, `-pe`). */
/** Whether a program's last name in small letters is an interpreter's, with or without its version (`python3.11`, `php8.2`). */
internal fun interpreter(lower: String): Boolean = lower in INTERPRETERS || lower.trimEnd { it in '0'..'9' || it == '.' || it == '-' } in INTERPRETERS

internal fun inlineFlag(arg: String): Boolean {
  if (arg == "-" || arg.startsWith("--eval") || arg.startsWith("--print") || arg.startsWith("--execute")) return true
  if (arg.length < 2 || arg[0] != '-' || arg[1] == '-') return false
  return arg.any { it == 'c' || it == 'e' || it == 'E' || it == 'r' || it == 'p' }
}

private val UNFOLLOWED = setOf("xargs", "parallel", "function")

/** Git's own options that take the next word as their value. */
private val GIT_TAKES_VALUE = setOf("-C", "-c", "--git-dir", "--work-tree", "--namespace", "--exec-path", "--config-env", "--super-prefix", "--attr-source")

/** The last name of a program as it is written. Zsh reads `=git` as the path of git, so one `=` before a letter is dropped. */
internal fun programName(word: String): String {
  val name = word.substringAfterLast('/')
  return if (name.length > 1 && name[0] == '=' && name[1].isLetter()) name.substring(1) else name
}

/** The index of git's subcommand among [words] after `git` at [at], and whether an option before it makes git run something else (`-c alias.x=…`). */
internal fun gitCommandAt(words: List<String>, at: Int): Pair<Int, Boolean> {
  var k = at + 1
  var configured = false
  while (k < words.size && words[k].startsWith("-")) {
    val option = words[k]
    // `-calias.p=push` is `-c alias.p=push`, and git looks for its subcommands' programs where `--exec-path` says.
    if (option.startsWith("-c") || option.startsWith("--config-env") || option.startsWith("--exec-path")) configured = true
    k += if (option in GIT_TAKES_VALUE) 2 else 1
  }
  return k to configured
}

/** Short options of `git rebase` that take a value: the rest of their cluster is that value. */
private const val REBASE_TAKES_VALUE = "sXSCx"

/**
 * The texts git runs as a command line for the subcommand at [sub] of [words]: the value of `rebase --exec` and `-x`
 * (also written `--exec=…` and `-x…`), and the words with white space after `submodule foreach` and `bisect run`.
 * A message (`commit -m`) is no command and is not returned.
 */
internal fun gitRunsText(words: List<ShellWord>, sub: Int): List<String> {
  val out = ArrayList<String>()
  when (words[sub].text) {
    "rebase" -> {
      var m = sub + 1
      while (m < words.size) {
        val arg = words[m].text
        val option = arg.substringBefore('=')
        if (option.length >= 4 && "--exec".startsWith(option)) {
          if (arg.length > option.length) out += arg.substring(option.length + 1) else if (m + 1 < words.size) out += words[++m].text
        }
        else if (arg.length > 1 && arg[0] == '-' && arg[1] != '-') {
          // A cluster of short options (`-ix`, `-kix`): `x` takes the rest of the cluster, or the next word. An option that takes a value of its own ends the cluster.
          val cluster = arg.substring(1)
          val value = cluster.indexOfFirst { it == 'x' || it in REBASE_TAKES_VALUE }
          if (value >= 0 && cluster[value] == 'x') {
            if (value + 1 < cluster.length) out += cluster.substring(value + 1) else if (m + 1 < words.size) out += words[++m].text
          }
        }
        m++
      }
    }
    "submodule", "bisect" -> {
      val last = if (words[sub].text == "submodule") "foreach" else "run"
      val at = (sub + 1 until words.size).firstOrNull { words[it].text == last }
      if (at != null) for (m in at + 1 until words.size) out += words[m].text
    }
  }
  return out
}

/** One text a pattern is tried against: [head], then [joined] from [from] on. Put together only when its start fits. */
private class Tried(val head: String, val joined: String, val from: Int, val wild: Boolean) {
  val length: Int get() = head.length + joined.length - from

  fun startsWith(prefix: String): Boolean {
    if (prefix.length > length) return false
    val inHead = minOf(prefix.length, head.length)
    if (!head.regionMatches(0, prefix, 0, inHead)) return false
    return prefix.length == inHead || joined.regionMatches(from, prefix, inHead, prefix.length - inHead)
  }

  fun text(): String = head + joined.substring(from)
}

private class Reading {
  /** How many places of pattern against text the comparisons with wildcards have gone through. */
  var work = 0L

  /** A comparison was left out: too long, or past the work that is done for one command. */
  var skipped = false
  val tried = ArrayList<Tried>()
  var followed = true
  var namesRules = false
}

internal fun lowerAscii(text: String): String = text.lowercase(java.util.Locale.ROOT)

private const val RULES_FILE = "j3.json"

private fun asWritten(text: String): String = text.replace(ANY_RUN, '*').replace(ANY_ONE, '?').replace(SUBSTITUTED.toString(), "\$x").replace(CONTROL, '\u0000')

private fun read(command: String, depth: Int, into: Reading, home: String?) {
  val scan = scanShell(command, home)
  if (!scan.followed) into.followed = false
  if (lowerAscii(command).contains(RULES_FILE)) into.namesRules = true
  for (target in scan.targets) if (lowerAscii(target.text).contains(RULES_FILE) || (target.wild && mayNameRulesFile(target.text))) into.namesRules = true
  // A shell that takes no comments would run what stands after the mark: it is tried too, though whether it can be followed does not count.
  // A comment in a comment in a comment is not read: what it would run is not followed.
  if (depth >= NESTED_MAX && scan.comments.isNotEmpty()) into.followed = false
  if (depth < NESTED_MAX) for (comment in scan.comments) {
    val before = into.followed
    read(comment, depth + 1, into, home)
    // Only a quote left open in it is forgiven (`# it's fine`): what else in it is not followed would not be followed if it ran.
    if (before && !into.followed) {
      val bare = Reading()
      read(comment.replace("'", "").replace("\"", ""), depth + 1, bare, home)
      if (bare.followed) into.followed = true
    }
  }
  for (segment in scan.segments) {
    val words = segment.words
    val count = words.size
    if (count > STARTS_MAX) into.followed = false
    val limit = minOf(count, STARTS_MAX)
    val texts = words.map { it.text }
    var wildAfter = false
    val wildFrom = BooleanArray(count + 1)
    for (k in count - 1 downTo 0) {
      wildAfter = wildAfter || words[k].wild
      wildFrom[k] = wildAfter
    }
    val joined = texts.joinToString(" ")
    val offsets = IntArray(count + 1)
    var at = 0
    for (k in 0 until count) {
      offsets[k] = at
      at += texts[k].length + 1
    }
    offsets[count] = joined.length
    var runsText = false
    val gitGiven = ArrayList<String>()
    for (k in 0 until count) if (lowerAscii(texts[k]).contains(RULES_FILE) || (words[k].wild && mayNameRulesFile(texts[k]))) into.namesRules = true
    // Git reads what to run from its environment too (`GIT_CONFIG_KEY_0=alias.p`, `GIT_CONFIG_PARAMETERS='…'`).
    for (k in 0 until count) if (texts[k].startsWith("GIT_") && assignment(texts[k])) into.followed = false
    // The program is the first word that sets no variable.
    var program = 0
    while (program < count && assignment(texts[program])) program++
    for (k in 0 until limit) {
      val word = words[k]
      val head = word.text
      // A word with white space in it is no program's name.
      if (head.isEmpty() || word.spaced) continue
      var name = programName(head)
      // One that starts with `*` after the first is most often a file's (`ls *.kt`): it is not tried as it stands, where it could be anything, but by its last
      // name without the wildcards before it (`*/bin/git`, `*git`). Behind a program that runs another, what it becomes is not followed.
      val leading = head[0] == ANY_RUN
      val starred = leading && k > program
      if (leading) {
        if (starred && runsText) into.followed = false
        // The program's own name with a wildcard before it (`*git`, `*/sh`) is told by the rest of it.
        name = name.trimStart(ANY_RUN)
        if (starred && name.isEmpty()) continue
      }
      if (into.tried.size > TRIED_MAX) {
        into.followed = false
        break
      }
      val rest = minOf(joined.length, offsets[k] + head.length)
      val plain = head.removePrefix("./")
      val lower = lowerAscii(name)
      val wild = wildFrom[k]
      if (!starred) into.tried += Tried(plain, joined, rest, wild)
      // A later word whose last name starts with `*` (`build/*`) is a file's, as above.
      val named = name.isNotEmpty() && (k == 0 || name[0] != ANY_RUN)
      if (named && name != plain) into.tried += Tried(name, joined, rest, wild)
      if (named && lower != name) into.tried += Tried(lower, joined, rest, wild)
      if (lower == "git") {
        val (subcommand, configured) = gitCommandAt(texts, k)
        if (configured) into.followed = false
        if (subcommand < count) gitGiven += gitRunsText(words, subcommand)
        if (subcommand > k + 1) {
          if (subcommand < count) into.tried += Tried("git ", joined, offsets[subcommand], wildFrom[subcommand]) else into.tried += Tried("git", joined, joined.length, false)
        }
      }
      // A file's name that ends as a program's (`ls *sh`) is taken for no shell: behind a program that runs another the line is not followed anyway.
      if (starred) continue
      if (lower in RUNS_TEXT) runsText = true
      if (lower in UNFOLLOWED) into.followed = false
      if (lower in SHELLS || interpreter(lower)) {
        var named = false
        var inline = false
        for (m in k + 1 until minOf(count, k + 1 + STARTS_MAX)) {
          val arg = texts[m]
          if (arg in INLINE_CODE || inlineFlag(arg)) inline = true
          if (arg.isNotEmpty() && !arg.startsWith("-")) named = true
        }
        // With no file and no text of its own it runs what comes on its input; another language's text is not read.
        if (!named || (inline && interpreter(lower))) into.followed = false
      }
    }
    if (runsText) {
      for (word in words) {
        val text = word.text
        val equals = text.indexOf('=')
        if (!word.spaced && equals <= 0) continue
        if (depth >= NESTED_MAX) {
          into.followed = false
          continue
        }
        val written = asWritten(text)
        if (word.spaced) read(written, depth + 1, into, home)
        // `alias name='command'`, `VAR='command'`
        if (equals > 0) read(written.substring(written.indexOf('=') + 1), depth + 1, into, home)
      }
    }
    for (text in gitGiven) {
      if (depth >= NESTED_MAX) into.followed = false else read(asWritten(text), depth + 1, into, home)
    }
  }
}

/**
 * Whether [command] says `HOME` as a word of its own other than in `$HOME` and `${HOME}`: `HOME=/tmp`, `export
 * HOME`, `read HOME`, `${HOME:=/tmp}`. Then the folder the caller knows may not be the one the command means.
 */
internal fun namesHome(command: String): Boolean {
  var at = command.indexOf("HOME")
  while (at >= 0) {
    val before = if (at > 0) command[at - 1] else ' '
    val after = if (at + 4 < command.length) command[at + 4] else ' '
    val inName = nameLetter(before) || nameLetter(after)
    val read = before == '$' || (before == '{' && at >= 2 && command[at - 2] == '$' && after == '}')
    if (!inName && !read) return true
    at = command.indexOf("HOME", at + 4)
  }
  return false
}

private fun nameLetter(c: Char): Boolean = c == '_' || c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

private fun hits(pattern: String, reading: Reading): Boolean {
  val space = pattern.indexOf(' ')
  val program = if (space < 0) pattern else pattern.substring(0, space)
  // The disk takes no note of the case of a program's name: the pattern's first word is tried in small letters too.
  val folded = lowerAscii(program) + pattern.substring(program.length)
  val first = pattern.indexOf('*')
  val prefix = if (first < 0) pattern else pattern.substring(0, first)
  val foldedPrefix = if (first < 0) folded else folded.substring(0, first)
  for (tried in reading.tried) {
    if (tried.wild) {
      if (tried.length > WILD_MAX) {
        reading.followed = false
        reading.skipped = true
      }
      else {
        val text = tried.text()
        for (form in if (folded != pattern) listOf(pattern, folded) else listOf(pattern)) {
          if (!mayStart(form, text)) continue
          // Counted before it is done: one comparison alone can be more than the whole.
          val cost = form.length.toLong() * text.length
          if (reading.work + cost > WORK_MAX) {
            reading.followed = false
            reading.skipped = true
            continue
          }
          reading.work += cost
          if (mayMatch(form, text)) return true
        }
      }
    }
    else {
      if (tried.startsWith(prefix) && starMatches(pattern, tried.text())) return true
      if (folded != pattern && tried.startsWith(foldedPrefix) && starMatches(folded, tried.text())) return true
    }
  }
  return false
}

/**
 * What the project's [rules] and j3's own [allow] rules say of a request of [kind] to run [command]. Only for kind
 * `execute`. In order: a `never` pattern, an `ask` pattern, an allow rule, nothing.
 *
 * `never` and `ask` are tried against every command the line holds: each part between `;`, `&&`, `||`, `|`, `&`
 * and line breaks, what stands in `$(…)`, backticks and brackets, the text given to a shell (`bash -c '…'`,
 * `eval`), and every later word of a part as the start of a command (`sudo -u a git push`, `env X=1 git push`),
 * without quotes and escapes, with the program by its last name, whatever its case, and git's own options before
 * its subcommand left out. A line j3 cannot follow (a substitution, a here-document, an open quote, a program fed
 * on its input, a control character, too long), or one that names `j3.json`, is asked whenever the project has
 * rules: `Ask("")`. So is a command that is not known (null).
 *
 * It matches text. A program that runs another under a name j3 does not know, an alias or a script, is not seen
 * through, and j3 does not claim to: it is no sandbox.
 *
 * With a [home] folder (the user's, given by the caller), a `~` and a `$HOME` at the start of a word, of the command
 * and of a pattern, are that folder: `rm -rf ~/.j3*` names `rm -rf /Users/x/.j3`. On [windows] so are `%USERPROFILE%`
 * and `$env:USERPROFILE`, wherever they stand.
 *
 * An allow rule is honoured only for one plain command ([isPlainCommand]) for which j3 would offer a rule itself
 * ([alwaysRule]): never for a line with a second command, and never for one that pushes, posts or runs other text.
 */
fun ruleVerdict(kind: String, command: String?, rules: ProjectRules, allow: List<String>, home: String? = null, windows: Boolean = j3.agents.ON_WINDOWS): RuleVerdict {
  if (!kind.equals("execute", ignoreCase = true)) return RuleVerdict.None
  val any = rules.never.isNotEmpty() || rules.ask.isNotEmpty()
  if (command == null || command.isBlank()) return if (any) RuleVerdict.Ask("") else RuleVerdict.None
  if (any) {
    val reading = Reading()
    val whole = homePath(home, windows)
    // A command that says `HOME` itself may change it: nothing is put in, and what `~` and `$HOME` become is not followed.
    val changed = namesHome(command)
    val folder = if (changed) null else whole
    read(command, 0, reading, folder)
    if (changed && command.indexOf('~') >= 0) reading.followed = false
    // The command is also tried as it is written, for a pattern that names the tilde itself (`ls ~*`).
    val written = if (folder != null && (command.indexOf('~') >= 0 || command.contains("HOME"))) Reading().also { read(command, 0, it, null) } else null
    // Windows has many ways to write one path: the command and the pattern are also compared with their paths in one form.
    // So are the names its shells have for the home folder: what they are is put in before the paths are looked at.
    val named = if (windows && whole != null) withWindowsHome(command, whole) else command
    // One that cannot be put in, or that makes the line too long to read, is not followed.
    if (named == null || named.length > COMMAND_MAX) reading.followed = false
    val formed = if (windows) Reading().also { read(onePathForm(named ?: command), 0, it, folder?.let { home -> onePathForm("$home/").trimEnd('/') }) } else null
    fun formedHit(pattern: String): Boolean = formed != null && hits(onePathForm(pattern), formed)
    // The pattern is tried as written and with its own `~` and `$HOME` made the folder: a quoted `'~'` of the command stays what it is.
    fun hit(pattern: String): Boolean =
      hits(pattern, reading) || (folder != null && withHome(pattern, folder).let { it != pattern && hits(it, reading) }) || (written != null && hits(pattern, written)) ||
      formedHit(if (folder == null) pattern else withHome(pattern, folder)) ||
      (windows && whole != null && formedHit(withHome(withWindowsHome(pattern, whole) ?: pattern, whole)))
    for (pattern in rules.never) if (hit(pattern)) return RuleVerdict.Never(pattern)
    for (pattern in rules.ask) if (hit(pattern)) return RuleVerdict.Ask(pattern)
    if (written != null && written.skipped) reading.followed = false
    if (!reading.followed || reading.namesRules) return RuleVerdict.Ask("")
  }
  if (alwaysRule(command) != null) for (pattern in allow) if (!noAllowRulePattern(pattern) && allowCovers(pattern, command)) return RuleVerdict.Allow(pattern)
  return RuleVerdict.None
}

const val RULES_PREFACE_FIRST: String = "[j3: this project's rules]"
const val RULES_PREFACE_LAST: String = "[j3: end of the rules]"
private const val RULES_PREFACE_WHY = "j3 refuses or asks the user about commands that match these patterns (* is any text). Do not look for another way to run them."

/** The rules as they are put before the user's first message of a thread, one pattern on a line; null with no rules. */
fun rulesPreface(rules: ProjectRules): String? {
  if (rules.never.isEmpty() && rules.ask.isEmpty()) return null
  val lines = ArrayList<String>()
  lines += RULES_PREFACE_FIRST
  lines += RULES_PREFACE_WHY
  if (rules.never.isNotEmpty()) {
    lines += "Never run:"
    lines += rules.never
  }
  if (rules.ask.isNotEmpty()) {
    lines += "Always asked:"
    lines += rules.ask
  }
  lines += RULES_PREFACE_LAST
  return lines.joinToString("\n")
}

/** What a thread says where a request was refused by a rule. The rule is the pattern, never the command. */
fun refusedNotice(rule: String): String = "Refused by this project's rule `${rule.replace('`', '\'')}` (j3.json). The agent was told no."
