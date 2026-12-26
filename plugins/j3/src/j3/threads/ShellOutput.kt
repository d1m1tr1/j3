package j3.threads

/** The name of the shell tool of Claude Code. */
const val CLAUDE_SHELL = "Bash"

/** The first line of a code fence, with the word that can stand behind it. */
private val FENCE_START = Regex("(`{3,})[a-z]*")

/** The first line of what Claude's shell tool says of a command that failed. */
private val FAILED_WITH = Regex("Exit code (\\d{1,9})")

/**
 * [text] without the code fence around it, when it is one fence from its first line to its last. Claude's adapter puts
 * one around the output of a command: it is longer than each fence in the output. Any other text is given back as it is.
 */
fun withoutFence(text: String): String {
  val lineEnd = text.indexOf('\n')
  if (lineEnd < 0) return text
  val fence = FENCE_START.matchEntire(text.substring(0, lineEnd))?.groupValues?.get(1) ?: return text
  if (!text.endsWith("\n$fence")) return text
  val inside = text.substring(lineEnd + 1, maxOf(lineEnd + 1, text.length - fence.length - 1))
  return if (inside.lineSequence().any { line -> line.trim().let { it.length >= fence.length && it.all { c -> c == '`' } } }) text else inside
}

/** What a command printed, and its [exitCode] when the text named it. */
data class ShellSaid(val output: String, val exitCode: Int?)

/** What [text] of Claude's shell tool says of a command: without its fence, and for one that [failed] without the line of its exit code. */
fun shellSaid(text: String, failed: Boolean): ShellSaid {
  val said = withoutFence(text)
  if (!failed) return ShellSaid(said, null)
  val code = FAILED_WITH.matchEntire(said.substringBefore('\n'))?.groupValues?.get(1)?.toIntOrNull() ?: return ShellSaid(said, null)
  return ShellSaid(said.substringAfter('\n', ""), code)
}

/** The output of [tool] for the user. A thread of an older j3 has the fence of Claude's adapter in it. */
fun shownOutput(tool: TranscriptItem.ToolCall): String? = if (tool.toolName == CLAUDE_SHELL) tool.output?.let(::withoutFence) else tool.output
