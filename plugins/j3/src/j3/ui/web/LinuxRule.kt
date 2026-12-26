package j3.ui.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/*
 * Ubuntu lets a program make Chromium's sandbox only when a rule of AppArmor names the program ([LinuxSandbox.NEEDS_PROFILE]).
 * j3 adds one for itself when the user says so. Linux asks for the password; j3 never sees it.
 */

internal const val RULE_FILE: String = "/etc/apparmor.d/j3"
internal const val RULE_MARK: String = "# Added by j3 so that the pages in its browser run in a sandbox."

/** The rule for the program at [path]; null for a path that AppArmor would read as more than one file. */
internal fun linuxRule(path: String): String? {
  if (!path.startsWith('/') || path.any { it.isISOControl() || it in "\"\\*?[]{}^@" }) return null
  return """
    |$RULE_MARK
    |abi <abi/4.0>,
    |include <tunables/global>
    |
    |profile j3-browser "$path" flags=(unconfined) {
    |  userns,
    |}
    |""".trimMargin()
}

/** Linux shows the first words of it in its question. Loads the rule and keeps it for the next start of the computer. What Linux does not take is not kept, and a file of another stays. */
private val SCRIPT = """
  # Allows the browser of j3 (/etc/apparmor.d/j3)
  set -eu
  to="$2/j3"
  if [ -L "${'$'}to" ]; then exit 3; fi
  if [ -e "${'$'}to" ] && [ ! -f "${'$'}to" ]; then exit 3; fi
  if [ -e "${'$'}to" ] && ! grep -qxF "$4" "${'$'}to"; then exit 3; fi
  new=${'$'}(mktemp "$2/.j3.XXXXXX")
  trap 'rm -f "${'$'}new"' EXIT
  printf %s "$1" > "${'$'}new"
  chmod 644 "${'$'}new"
  "$3" -r "${'$'}new"
  mv -f "${'$'}new" "${'$'}to"
  trap - EXIT
""".trimIndent()

/** No file of the user is handed to the administrator: the rule itself is a word of the command. */
internal fun ruleCommand(rule: String, folder: String, parser: String): List<String> =
  listOf("/bin/sh", "-c", SCRIPT, "sh", rule, folder, parser, RULE_MARK)

enum class RuleResult { ADDED, CANCELLED, FAILED }

/** Asks for the password and adds the rule for the j3 that runs. It counts from the next start of j3. */
internal suspend fun allowBrowserPages(): RuleResult {
  val rule = ProcessHandle.current().info().command().orElse(null)?.let(::linuxRule) ?: return RuleResult.FAILED
  return runInterruptible(Dispatchers.IO) {
    try {
      val command = ruleCommand(rule, RULE_FILE.substringBeforeLast('/'), "/usr/sbin/apparmor_parser")
      val process = ProcessBuilder(listOf("pkexec", "--disable-internal-agent") + command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
      process.outputStream.close()
      when (process.waitFor()) {
        0 -> RuleResult.ADDED
        126 -> RuleResult.CANCELLED // The user closed the question for the password.
        else -> RuleResult.FAILED
      }
    }
    catch (_: IOException) {
      RuleResult.FAILED
    }
  }
}
