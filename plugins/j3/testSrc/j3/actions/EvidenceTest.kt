package j3.actions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EvidenceTest {
  private val pattern = "Test cases: finished with (\\d+) passing.* (\\d+) failing"
  private val test = ProjectCommand("Test", "./bazel.cmd test //plugins/j3:j3-tests_test", CommandKind.TEST, pattern)
  private val build = ProjectCommand("Build", "./installers.cmd -Dintellij.build.target.os=current", CommandKind.BUILD)
  private val lint = ProjectCommand("Lint", "tools/lint.sh", CommandKind.LINT)

  @Test
  fun `a command gets its kind and its pattern from the file`() {
    val file = ProjectActions.parse("""{"scripts":[
      {"name":"Test","command":" ./bazel.cmd test //x ","kind":"test","summary":"finished with (\\d+) passing.* (\\d+) failing"},
      {"name":"Build","command":"make","kind":"build"},{"name":"dev","command":"npm run dev"}]}""")
    assertNull(file.problem)
    assertEquals(listOf(CommandKind.TEST, CommandKind.BUILD, null), file.scripts.map { it.kind })
    assertEquals("finished with (\\d+) passing.* (\\d+) failing", file.scripts[0].summary)
    assertEquals(listOf(CommandKind.TEST, CommandKind.BUILD), declaredKinds(file.scripts))
    // The same text after trimming, and nothing that only looks like it.
    assertEquals(ProjectCommand("Test", "./bazel.cmd test //x", CommandKind.TEST, file.scripts[0].summary), declaredCommand(file.scripts, "./bazel.cmd test //x\n"))
    assertNull(declaredCommand(file.scripts, "./bazel.cmd test //x --flag"))
    assertNull(declaredCommand(file.scripts, "bazel test //x"))
    // A command with no kind is no test, build or lint run, whatever it is called.
    assertNull(declaredCommand(file.scripts, "npm run dev"))
    assertNull(declaredCommand(file.scripts, "  "))
  }

  @Test
  fun `a kind j3 does not know, and a pattern that cannot be used, are problems of the file`() {
    fun problem(script: String) = ProjectActions.parse("""{"scripts":[{"name":"t","command":"x",$script}]}""").let { it.problem to it.scripts }
    assertEquals("j3.json: \"kind\" of script 1 must be \"test\", \"build\" or \"lint\"." to emptyList<ProjectScript>(), problem(""""kind":"deploy""""))
    assertEquals("j3.json: \"kind\" of script 1 must be \"test\", \"build\" or \"lint\"." to emptyList<ProjectScript>(), problem(""""kind":3"""))
    assertEquals("j3.json: \"summary\" of script 1 must be a pattern, as text." to emptyList<ProjectScript>(), problem(""""summary":["a"]"""))
    assertEquals("j3.json: \"summary\" of script 1 cannot be used: it is longer than 300 characters." to emptyList<ProjectScript>(), problem(""""summary":"(${"a".repeat(300)})""""))
    assertEquals("j3.json: \"summary\" of script 1 cannot be used: it is no regular expression." to emptyList<ProjectScript>(), problem(""""summary":"(\\d+""""))
    assertEquals("j3.json: \"summary\" of script 1 cannot be used: it needs one group for what passed, or two: what passed and what failed." to emptyList<ProjectScript>(),
                 problem(""""summary":"\\d+ passing""""))
    assertNotNull(summaryProblem("(a)(b)(c)"))
    assertNull(summaryProblem("(\\d+) passing"))
    assertNull(summaryProblem("(${"a".repeat(298)})"))
  }

  @Test
  fun `the result is the last line the pattern matches, and red when something failed`() {
    val passed = evidence(test, 0, sequenceOf("Test cases: finished with 10 passing, 0 skipped and 1 failing out of 11", "noise", "Test cases: finished with 2639 passing, 0 skipped and 0 failing out of 2639 test cases", "bye"), 581_000)
    assertEquals(Evidence(CommandKind.TEST, test.command, EvidenceState.ENDED, "2,639 passing · 0 failing", 2639, 0, 0, 581_000, counted = true), passed)
    assertEquals("exit 0 · counted by the project's pattern for test", passed.note)
    assertEquals("9m 41s", evidenceTime(passed))
    val failed = evidence(test, 3, sequenceOf("Test cases: finished with 2638 passing, 0 skipped and 1 failing out of 2639 test cases"), 552_000)
    assertEquals(EvidenceState.FAILED to "2,638 passing · 1 failing", failed.state to failed.result)
    assertEquals("exit 3 · the agent's own words stay as they are; j3 marks nothing in them", failed.note)
    // A line that says something failed is a failure whatever the exit code says.
    assertEquals(EvidenceState.FAILED, evidence(test, 0, sequenceOf("Test cases: finished with 5 passing and 2 failing"), 1_000).state)
    // And an exit code that is not 0 is one whatever the line says.
    assertEquals(EvidenceState.FAILED to "7 passing · 0 failing", evidence(test, 1, sequenceOf("Test cases: finished with 7 passing and 0 failing"), 1_000).let { it.state to it.result })
    // One group: what passed, and nothing said of what failed.
    val one = evidence(test.copy(summary = "(\\d[\\d,]*) tests? passed"), 0, sequenceOf("1,204 tests passed"), 38_000)
    assertEquals(Evidence(CommandKind.TEST, test.command, EvidenceState.ENDED, "1,204 passing", 1204, null, 0, 38_000, counted = true), one)
    assertEquals("38s", evidenceTime(one))
  }

  @Test
  fun `with no pattern, or no line it matches, the result is the exit code and the time`() {
    val built = evidence(build, 0, sequenceOf("BUILD SUCCESSFUL"), 1_443_000)
    assertEquals(Evidence(CommandKind.BUILD, build.command, EvidenceState.ENDED, "exit 0", exit = 0, tookMs = 1_443_000), built)
    assertNull(built.note)
    assertEquals("24m 03s", evidenceTime(built))
    assertEquals(EvidenceState.FAILED to "exit 2", evidence(build, 2, emptySequence(), 5_000).let { it.state to it.result })
    val noLine = evidence(test, 0, sequenceOf("nothing counted here"), 1_000)
    assertEquals("exit 0" to false, noLine.result to noLine.counted)
    assertNull(noLine.note)
    // An agent that says no exit code: ended, or failed when it said so.
    assertEquals("ended", evidence(build, null, emptySequence(), 1_000, RunEnd.ENDED).result)
    assertEquals(EvidenceState.FAILED to "failed", evidence(build, null, emptySequence(), 1_000, RunEnd.FAILED).let { it.state to it.result })
  }

  @Test
  fun `a command that runs, and one that was stopped, say so and count nothing`() {
    val running = evidence(lint, null, sequenceOf("Test cases: finished with 1 passing and 0 failing"), 42_000)
    assertEquals(Evidence(CommandKind.LINT, lint.command, EvidenceState.RUNNING, "running", tookMs = 42_000), running)
    assertEquals("0:42", evidenceTime(running))
    val stopped = evidence(test, null, sequenceOf("Test cases: finished with 1 passing and 0 failing"), 70_000, RunEnd.STOPPED)
    assertEquals(EvidenceState.STOPPED to "stopped", stopped.state to stopped.result)
    assertEquals(false, stopped.counted)
    assertNull(stopped.note)
    assertEquals("1:10", evidenceTime(stopped))
    assertEquals("", evidenceTime(stopped.copy(tookMs = -1)))
  }

  @Test
  fun `a pattern that does not end on a line counts nothing, within its time, and throws nothing`() {
    // Every repeat reads letters, and there are many of them: slow on a long line that almost matches.
    val slow = ".*.*.*.*.*.*.*x(\\d+)"
    assertNull(summaryProblem(slow))
    val line = "a".repeat(1_500) + "!"
    val started = System.nanoTime()
    assertNull(countedLine(slow, sequenceOf(line), lineMs = 50, totalMs = 200))
    val took = (System.nanoTime() - started) / 1_000_000
    assertTrue(took < 2_000, "took $took ms")
    // Many such lines: all of them together have one limit.
    val again = System.nanoTime()
    assertNull(countedLine(slow, generateSequence { line }.take(300), lineMs = 50, totalMs = 200))
    assertTrue((System.nanoTime() - again) / 1_000_000 < 3_000)
    // A line that took too long does not hide an earlier one that is counted in time.
    assertEquals(Counted(3, null), countedLine(slow, sequenceOf("x3", line), lineMs = 50, totalMs = 2_000))
    // What is no pattern, or too long, counts nothing and throws nothing.
    assertNull(countedLine("(\\d+", sequenceOf("1"), 50, 200))
    assertNull(countedLine("(" + "a".repeat(400) + ")", sequenceOf("a".repeat(400)), 50, 200))
    // A group that holds no number is no count; a number too long to be one is not one.
    assertNull(countedLine("(\\w+) passing", sequenceOf("many passing"), 50, 200))
    assertNull(countedLine("(\\d+) passing", sequenceOf("12345678901234567890 passing"), 50, 200))
    // Only the last lines of an output are looked at, and of a line only its start.
    assertNull(countedLine("(\\d+) passing", sequenceOf("7 passing") + generateSequence { "x" }.take(SUMMARY_LINES), 50, 2_000))
    assertNull(countedLine("(\\d+) passing", sequenceOf(" ".repeat(SUMMARY_LINE_CHARS) + "7 passing"), 50, 2_000))
  }

  // --- Codex on the evidence cards ---------------------------------------------------------------------------------

  @Test
  fun `only a pattern whose every repeat reads a letter is taken, since no clock stops what reads none`() {
    // Repeats of nothing, by a count or by halves: the time of a line is never looked at while they run.
    for (pattern in listOf(
      "(?:^){2147483647}+(\\d+)", "(?:^)?".repeat(40) + "(?!)(\\d+)", "(a+)+\$ (\\d+)", "(\\d{1,9}) passing", "(\\d+)*x", "(\\d+)? passing", "(?i)(\\d+)", "(?<n>\\d+)", "((\\d)+) x",
      "(\\d+) \\Q{1000}\\E", "(\\d+)\\1", "(\\d++) x", "(\\d+?) x", "(\\d+) \\p{L}", "(\\d+) [a-z&&[^b]]", "(\\d+) {3}",
    )) assertEquals(SUMMARY_NOT_TAKEN, summaryProblem(pattern), pattern)
    assertNull(countedLine("(?:^)?".repeat(40) + "(?!)(\\d+)", sequenceOf("1"), 50, 200))
    // What is taken: text, the classes, a set, any character, the ends of a line, one or the other, and * + ? after one character.
    for (pattern in listOf(
      "Test cases: finished with (\\d+) passing.* (\\d+) failing", "(\\d[\\d,]*) tests? passed", "^(\\d+) passing\$", "ok (\\d+)|passed (\\d+)", "\\[(\\d+)\\] \\{done\\}\\.",
      "(\\d+)\\s+of\\s+\\d+\\b", "([0-9]+)[^0-9]*x",
    )) assertNull(summaryProblem(pattern), pattern)
    assertEquals(Counted(12, 3), countedLine("(\\d+) passing, (\\d+) failing", sequenceOf("12 passing, 3 failing"), 50, 200))
  }

  @Test
  fun `the last lines of an output never begin with a piece of a line`() {
    // Cut in the middle of a line: that line is not among them.
    val output = "x".repeat(3_000) + "7 passing\n" + "y".repeat(262_134)
    assertEquals(listOf("y".repeat(262_134)), j3.ui.chat.tailLines(output).toList())
    // Cut at the end of a line, and not cut at all: every line is whole.
    assertEquals(listOf("7 passing", "ok"), j3.ui.chat.tailLines("7 passing\nok").toList())
    val exact = "a\n" + "b".repeat(262_144)
    assertEquals(listOf("b".repeat(262_144)), j3.ui.chat.tailLines(exact).toList())
  }

  @Test
  fun `a line too long to be looked at whole counts nothing, rather than what a piece of it says`() {
    val pattern = "(\\d+) passing.* (\\d+) failing"
    // Whole, the line says three failed; its first characters alone would say none.
    val long = "10 passing 0 failing" + " ".repeat(SUMMARY_LINE_CHARS) + " 3 failing"
    assertNull(countedLine(pattern, sequenceOf(long), 50, 2_000))
    assertEquals("exit 0" to EvidenceState.ENDED, evidence(test.copy(summary = pattern), 0, sequenceOf(long), 1_000).let { it.result to it.state })
    // An earlier line that is whole still counts.
    assertEquals(Counted(4, 1), countedLine(pattern, sequenceOf("4 passing 1 failing", long), 50, 2_000))
  }

  @Test
  fun `a row of the last result says the first number, the time and the turn`() {
    val passed = evidence(test, 0, sequenceOf("Test cases: finished with 2639 passing, 0 skipped and 0 failing"), 581_000)
    assertEquals("2,639 passing" to "9m 41s · turn 4", EvidenceRow(CommandKind.TEST, passed, 4).let { it.result to it.dim })
    val failed = evidence(test, 3, sequenceOf("Test cases: finished with 2638 passing, 0 skipped and 1 failing"), 552_000)
    assertEquals("2,638 passing · 1 failing", EvidenceRow(CommandKind.TEST, failed, 2).result)
    assertEquals("exit 0" to "24m · turn 4", EvidenceRow(CommandKind.BUILD, evidence(build, 0, emptySequence(), 1_443_000), 4).let { it.result to it.dim })
    assertEquals("not run in this thread" to "", EvidenceRow(CommandKind.LINT, null, 0).let { it.result to it.dim })
    assertEquals("turn 1", EvidenceRow(CommandKind.BUILD, evidence(build, 0, emptySequence(), -1), 1).dim)
  }
}
