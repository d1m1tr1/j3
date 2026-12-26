package j3.ui.panel

/** How the shell that runs in a terminal reads a name in quotes. */
internal enum class ShellQuotes { UNIX, POWERSHELL, CMD }

/** PowerShell ends a name in single quotes at each of these, not only at the plain one. */
private const val POWERSHELL_QUOTES = "'\u2018\u2019\u201a\u201b"
private const val POWERSHELL_DOUBLE_QUOTES = "\u201c\u201d\u201e"

/**
 * How the shell started with [command] reads quotes; null for one j3 does not know, and then nothing is typed. The `bash` of
 * [windows] itself is that of another system (WSL), where `C:/work` is no path.
 */
internal fun shellQuotes(command: List<String>?, windows: Boolean): ShellQuotes? {
  if (!windows) return ShellQuotes.UNIX
  val program = command?.firstOrNull()?.replace('\\', '/')?.lowercase() ?: return null
  return when (program.substringAfterLast('/').removeSuffix(".exe")) {
    "powershell", "pwsh" -> ShellQuotes.POWERSHELL
    "cmd" -> ShellQuotes.CMD
    "bash", "sh", "zsh" -> ShellQuotes.UNIX.takeUnless { !program.contains('/') || "/system32/" in program || "/sysnative/" in program || "/windowsapps/" in program }
    else -> null
  }
}

/**
 * [command], one of a project, as it is typed into the shell started with [shell]. The PowerShell that comes with Windows
 * does not know `&&` and `||`, which such commands are full of: there `cmd` runs the line, as it does for npm's scripts.
 * That PowerShell hands the quotes in the line on as they stand, and `/s` takes away only the pair around it.
 */
internal fun projectCommandLine(command: String, shell: List<String>?, windows: Boolean): String {
  val program = shell?.firstOrNull()?.replace('\\', '/')?.lowercase()?.substringAfterLast('/')?.removeSuffix(".exe")
  if (!windows || program != "powershell" || "&&" !in command && "||" !in command) return command
  return "cmd /d /s /c '" + command.map { if (it in POWERSHELL_QUOTES) "$it$it" else "$it" }.joinToString("") + "'"
}

/**
 * [names], whole paths of Windows, as they are typed into a shell of [quotes]: each quoted, a space after it, and no line
 * end. Null when one has a character that this shell reads as something else also in quotes: `%` in cmd.
 */
internal fun windowsShellPaths(names: List<String>, quotes: ShellQuotes): String? {
  if (names.isEmpty() || names.any { name -> !j3.agents.isWholeWindowsPath(name) || name.any { it.isISOControl() || it == '"' } }) return null
  if (quotes == ShellQuotes.CMD && names.any { '%' in it }) return null
  return names.joinToString(" ", postfix = " ") { name ->
    when (quotes) {
      ShellQuotes.UNIX -> "'" + name.replace('\\', '/').replace("'", "'\\''") + "'"
      ShellQuotes.POWERSHELL -> "'" + name.replace('/', '\\').map { if (it in POWERSHELL_QUOTES) "$it$it" else "$it" }.joinToString("") + "'"
      // Behind a `\` cmd itself ends the name all the same, and the program that gets it does not: a folder ends without one.
      ShellQuotes.CMD -> "\"" + name.replace('/', '\\').let { if (it.length > 3) it.trimEnd('\\') else it } + "\""
    }
  }
}

/** Whether what is [typed] ends inside a quote, or behind the sign that takes the next letter as it is, as a shell of [quotes] reads it. */
internal fun quoteOpen(typed: String, quotes: ShellQuotes): Boolean {
  if (quotes == ShellQuotes.UNIX) return quoteOpen(typed)
  val escape = if (quotes == ShellQuotes.CMD) '^' else '`'
  var open: Char? = null
  var at = 0
  while (at < typed.length) {
    val c = typed[at++]
    val kind = when {
      c == '"' || (quotes == ShellQuotes.POWERSHELL && c in POWERSHELL_DOUBLE_QUOTES) -> '"'
      quotes == ShellQuotes.POWERSHELL && c in POWERSHELL_QUOTES -> '\''
      else -> null
    }
    when {
      // In cmd the sign is a letter like any other in quotes; in PowerShell only in single ones.
      c == escape && (open == null || (quotes == ShellQuotes.POWERSHELL && open == '"')) -> if (at++ >= typed.length) return true
      kind == null -> {}
      open == null -> open = kind
      open == kind -> open = null
    }
  }
  return open != null
}
