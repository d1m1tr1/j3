package j3.talk

import j3.agents.ToolStatus
import j3.git.maskedLine
import j3.permissions.rules.scanShell

internal data class RunSummary(
  val target: String,
  val outcome: String,
  val counts: Map<String, Int>,
  val failures: List<String>,
  val partial: Boolean,
)

private const val MAX_OUTPUT = 32_768
private const val MAX_FAILURES = 8
private val changeDirectory = Regex("""^cd\s+([\w./~-]+|'[^'\n]+'|"[^"`$\n]+")\s*&&\s*""")
private val tailAndExit = Regex(
  """>\s*([\w./-]+)\s+2>&1;\s*(\w+)=\$\?;\s*tail\s+-(?:n\s+)?\d+\s+\1;\s*exit\s+"?\$\2"?$""",
)
private val selector = Regex("""[A-Za-z0-9_.:*#/-]+(?:;[A-Za-z0-9_.:*#/-]+)*""")
private val credential = Regex("""(?i)[a-f0-9]{32}|gh[pousr]_|github_pat_|sk-|AKIA[A-Z0-9]{16}|xox[baprs]-|://""")

private fun safeName(value: String, mask: (String) -> String): Boolean {
  if (value.length > 160 || credential.containsMatchIn(value) || mask(value) != value) return false
  // A test selector uses # between the class and method. The Git filter treats it as a URL fragment.
  val plain = value.replace('#', '.')
  return maskedLine(plain) == plain
}

private data class RunTarget(val label: String, val tests: Boolean)

internal fun isRunCommand(command: String): Boolean = runTarget(command) { it } != null

/** The caller must check the directory against the checkout before use. */
internal fun runDirectory(command: String): String? {
  val text = command.trim()
  if (!isRunCommand(text)) return null
  val directory = changeDirectory.find(text)?.groupValues?.get(1) ?: return "."
  return directory.removeSurrounding("'").removeSurrounding("\"").takeIf {
    it.isNotBlank() && it != "-" && !it.startsWith('~') && '\\' !in it && it.none(Char::isISOControl)
  }
}

/** Only use the executable and known selectors. The rest of the command can contain credentials. */
private fun runTarget(command: String, mask: (String) -> String): RunTarget? {
  if (command.length !in 1..8_000) return null
  val direct = command.trim().replaceFirst(changeDirectory, "")
  val simple = if ("2>&1;" in direct) direct.replaceFirst(tailAndExit, "") else direct
  val scan = scanShell(simple)
  if (!scan.followed || simple.endsWith('&')) return null
  val words = scan.segments.singleOrNull()?.words?.map { it.text } ?: return null
  val executable = words.firstOrNull() ?: return null
  if (executable.any { it.isWhitespace() || it.isISOControl() }) return null
  val program = executable.substringAfterLast('/')
  val verb = words.getOrNull(1)
  fun safe(value: String?): String? = value?.takeIf {
    safeName(it, mask) && selector.matches(it) && !it.startsWith('-')
  }
  fun flag(name: String): String {
    val at = words.indexOf(name)
    if (at < 0) return ""
    return safe(words.getOrNull(at + 1))?.let { " $name $it" }.orEmpty()
  }
  return when (program) {
    "tests.cmd" -> RunTarget("tests.cmd" + flag("--module") + flag("--test"), true)
    "bazel", "bazel.cmd", "bazelisk" -> {
      if (verb != "test" && verb != "build") return null
      val label = safe(words.getOrNull(2))?.takeIf { it.startsWith("//") || it.startsWith(':') }
      RunTarget("bazel $verb" + label?.let { " $it" }.orEmpty(), verb == "test")
    }
    "gradlew", "gradle", "mvn", "mvnw", "cargo", "go", "dotnet", "swift" -> when (verb) {
      "test", "build" -> RunTarget("$program $verb", verb == "test")
      else -> null
    }
    "npm", "pnpm", "yarn", "bun" -> {
      val task = if (verb == "run") words.getOrNull(2) else verb
      if (task == "test" || task == "build") RunTarget("$program $task", task == "test") else null
    }
    "pytest" -> RunTarget("pytest", true)
    "python", "python3" -> if (verb == "-m" && words.getOrNull(2) == "pytest") RunTarget("pytest", true) else null
    "node" -> if (verb == "--test") RunTarget("node --test", true) else null
    else -> null
  }
}

private val testTotals = Regex("""Results: ([0-9,]+) tests?, ([0-9,]+) passed, ([0-9,]+) failed, ([0-9,]+) skipped(?: \([^)]*\))?""")
private val digits = Regex("""(?:\d+|\d{1,3}(?:,\d{3})+)""")
private val gradleTotals = Regex("""(\d+) tests? completed(?:, (\d+) failed)?(?:, (\d+) skipped)?""")
private val failedTest = Regex("""([\w.]+)#([^#]+) :: \[FAILED]""")
private val methodName = Regex("""[a-zA-Z_][a-zA-Z0-9_]*""")
private val failedTarget = Regex("""(?:FAIL: )?(//[\w./:-]+)(?:\s+FAILED(?: in [\d.]+s)?)?""")
private val ansiColor = Regex("""\x1b\[[0-9;]*m""")

private fun totals(line: String): Map<String, Int>? {
  val result = testTotals.matchEntire(line) ?: gradleTotals.matchEntire(line) ?: return null
  val values = result.groupValues.drop(1).map {
    if (it.isEmpty()) 0
    else if (digits.matches(it)) it.replace(",", "").toIntOrNull() ?: return null
    else return null
  }
  val total = values.first()
  val failed = values[values.lastIndex - 1]
  val skipped = values.last()
  if (failed > total || skipped > total - failed) return null
  val passed = total - failed - skipped
  if (values.size == 4 && passed != values[1]) return null
  return mapOf("total" to total, "passed" to passed, "failed" to failed, "skipped" to skipped)
}

/** Read only a bounded part of the stored output. Never return a raw line, an assertion message or a stack trace. */
internal fun runSummary(
  command: String, output: String?, exit: Int?, status: ToolStatus, interrupted: Boolean, mask: (String) -> String,
): RunSummary? {
  val target = runTarget(command, mask) ?: return null
  val raw = output.orEmpty()
  var partial = raw.length > MAX_OUTPUT || command.endsWith('…')
  val tail = if (raw.length > MAX_OUTPUT) raw.takeLast(MAX_OUTPUT).substringAfter('\n', "") else raw
  var counts = emptyMap<String, Int>()
  val failures = linkedSetOf<String>()
  var buildFailed = false
  var failed = false
  var zero = false
  for (text in tail.lineSequence()) {
    if (text.length > 1_024 || text.startsWith("[j3: ") && text.endsWith(" characters left out]")) {
      partial = true
      continue
    }
    val line = ansiColor.replace(text, "").trim()
    if (line.startsWith("ERROR: Build did NOT complete successfully") || line.startsWith("FAILURE: Build failed") ||
        line == "BUILD FAILED" || line.startsWith("error: could not compile ")) buildFailed = true
    if (!target.tests) continue
    if (line.startsWith("No tests found") || line.startsWith("No tests were found") || line.startsWith("no tests ran") ||
        line == "0 tests" || line == "# tests 0") zero = true
    totals(line)?.let { counts = it }
    val name = when {
      line.endsWith(" :: [FAILED]") -> failedTest.matchEntire(line)?.let {
        val (type, method) = it.destructured
        if (methodName.matches(method)) "$type#$method" else type
      }
      line.startsWith("FAIL: //") || line.startsWith("//") && "FAILED" in line -> failedTarget.matchEntire(line)?.groupValues?.get(1)
      else -> null
    } ?: continue
    failed = true
    if (failures.size >= MAX_FAILURES || !safeName(name, mask)) {
      partial = true
    }
    else failures += name
  }
  val outcome = when {
    interrupted || exit == 130 || exit == 143 -> "cancelled"
    status == ToolStatus.PENDING || status == ToolStatus.RUNNING -> "running"
    (counts["failed"] ?: 0) > 0 || failed -> "failed"
    buildFailed || !target.tests && (status == ToolStatus.FAILED || exit != null && exit != 0) -> "build_failed"
    zero || counts["total"] == 0 -> "no_tests"
    status == ToolStatus.FAILED || exit != null && exit != 0 -> "failed"
    exit == 0 || (counts["passed"] ?: 0) > 0 -> "passed"
    else -> "unknown"
  }
  return RunSummary(target.label, outcome, counts, failures.toList(), partial || target.tests && counts.isEmpty())
}
