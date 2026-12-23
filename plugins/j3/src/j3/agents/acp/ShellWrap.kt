package j3.agents.acp

/** The name that the Codex adapter gives of itself. */
internal const val CODEX_IMPLEMENTATION: String = "@agentclientprotocol/codex-acp"

/** The places of a system's own shells. A program of the same name elsewhere, or found on `PATH`, can do more than run the text. */
private val SHELL_PLACES = listOf("/bin", "/usr/bin", "/usr/local/bin", "/opt/homebrew/bin")

/** The shells that Codex runs a command in: those of the system, and the user's own. */
private val SHELLS: Set<String> = SHELL_PLACES.flatMap { place -> listOf("bash", "zsh", "sh").map { "$place/$it" } }.toSet() +
                                  setOfNotNull(System.getenv("SHELL")?.takeIf { it.startsWith("/") && it.substringAfterLast('/') in setOf("bash", "zsh", "sh") })

/** What a shell reads as itself outside quotes. */
private const val PLAIN_SIGNS = "_-./:=@%+,"

/** What a backslash makes plain between double quotes. */
private const val ESCAPED_IN_DOUBLE = "\\\"$`"

/**
 * The command that [command] gives to a shell, when [command] is nothing but `<shell> -lc <word>` with one of [SHELLS]. Codex runs each
 * command in the user's shell. Since 2.17.0 its adapter names the whole line, before it named what the shell is given.
 * The word is read as a shell reads it. Any other line stays as it is: one with more after the word, and one whose
 * word the outer shell would fill in or change.
 */
internal fun withoutShell(command: String): String {
  val head = SHELLS.firstNotNullOfOrNull { shell -> listOf("$shell -lc ", "$shell -c ").firstOrNull { command.startsWith(it) } } ?: return command
  return oneWord(command, head.length)?.takeIf { it.isNotBlank() } ?: command
}

/** The text from [from] on as one word of a shell, without its quotes; null when it is not exactly one plain word. */
private fun oneWord(text: String, from: Int): String? {
  val out = StringBuilder()
  var at = from
  while (at < text.length) {
    val c = text[at++]
    when {
      c == '\'' -> {
        val end = text.indexOf('\'', at)
        if (end < 0) return null
        out.append(text, at, end)
        at = end + 1
      }
      c == '"' -> {
        while (true) {
          val inner = text.getOrNull(at++) ?: return null
          if (inner == '"') break
          if (inner == '$' || inner == '`') return null
          // A shell drops both signs: the word is not what stands here.
          if (inner == '\\' && text.getOrNull(at) == '\n') return null
          if (inner == '\\' && text.getOrNull(at)?.let { it in ESCAPED_IN_DOUBLE } == true) out.append(text[at++]) else out.append(inner)
        }
      }
      c == '\\' -> out.append(text.getOrNull(at++)?.takeIf { it != '\n' } ?: return null)
      c.isLetterOrDigit() || c in PLAIN_SIGNS -> out.append(c)
      else -> return null
    }
  }
  return out.toString()
}
