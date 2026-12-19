package j3.talk

import j3.agents.ToolStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunSummaryTest {
  private fun summary(
    command: String = "./tests.cmd --module intellij.j3.tests --test 'j3.FooTest;j3.BarTest'",
    output: String? = null, exit: Int? = 0, status: ToolStatus = ToolStatus.DONE, interrupted: Boolean = false,
  ) = checkNotNull(runSummary(command, output, exit, status, interrupted) { it.replace("PrivateKey", "…") })

  @Test
  fun aStoredTestSummaryIncludesOnlyStructuredResults() {
    val result = summary(output = """
      j3.FooTest#crash :: [FAILED]
      java.lang.Exception: key=PrivateKey
      j3.BarTest#an assertion with a password :: [FAILED]
      j3.FooTest#PrivateKey :: [FAILED]
      Results: 1,234 tests, 1,230 passed, 3 failed, 1 skipped (500 ms)
    """.trimIndent(), exit = 1)
    assertEquals("tests.cmd --module intellij.j3.tests --test j3.FooTest;j3.BarTest", result.target)
    assertEquals("failed", result.outcome)
    assertEquals(mapOf("total" to 1234, "passed" to 1230, "failed" to 3, "skipped" to 1), result.counts)
    assertEquals(listOf("j3.FooTest#crash", "j3.BarTest"), result.failures)
    assertTrue(result.partial)
  }

  @Test
  fun selectTheRunAndNeverReadTheLogFileOrOtherCommands() {
    val command = """cd 'my project' && ./bazel.cmd test //plugins/j3:j3-tests >/tmp/run.log 2>&1; rc=$?; tail -8 /tmp/run.log; exit ${'$'}rc"""
    assertEquals("my project", runDirectory(command))
    assertEquals("bazel test //plugins/j3:j3-tests", summary(command).target)
    assertEquals(".", runDirectory("go test ./..."))
    assertNull(runDirectory("cd - && npm test"))
    assertNull(runDirectory("cd a && cd b && npm test"))
    assertNull(runDirectory("cd \$UNTRUSTED && npm test"))
    for (other in listOf("echo 'npm test'", "cat /tmp/tests.cmd", "git status && go test", "npm test || true",
                         "pytest ; cat secrets", "echo $(npm test)", "bash -c 'go test ./...'")) {
      assertFalse(isRunCommand(other), other)
    }
  }

  @Test
  fun cancellationAndLiveStatusWinOverEarlySuccess() {
    val output = "Results: 1 test, 1 passed, 0 failed, 0 skipped"
    assertEquals("cancelled", summary(output = output, interrupted = true).outcome)
    assertEquals("cancelled", summary(exit = 130).outcome)
    assertEquals("running", summary(output = output, status = ToolStatus.RUNNING).outcome)
    assertEquals("running", summary(status = ToolStatus.PENDING).outcome)
    assertEquals("passed", summary(output = output, exit = null).outcome)
    assertEquals("unknown", summary(exit = null).outcome)
    assertEquals("failed", summary(output = output, status = ToolStatus.FAILED).outcome)
  }

  @Test
  fun noTestsAndBuildFailuresStaySeparate() {
    assertEquals("no_tests", summary(output = "Results: 0 tests, 0 passed, 0 failed, 0 skipped").outcome)
    assertEquals("no_tests", summary("pytest", "no tests ran in 1.2s", 5).outcome)
    assertEquals("build_failed", summary("bazel build //plugins/j3:j3", "ERROR: PrivateKey", 1).outcome)
    assertEquals("build_failed", summary("./gradlew test", "FAILURE: Build failed with an exception.", 1).outcome)
    assertEquals("failed", summary("./gradlew test", "3 tests completed, 1 failed\nFAILURE: Build failed").outcome)
    assertEquals("failed", summary("bazel test //a:b", "FAIL: //a:b\nERROR: Build did NOT complete successfully").outcome)
    assertEquals("passed", summary("npm run build").outcome)
  }

  @Test
  fun maskBeforeShowingSelectorsAndLimitFailures() {
    val result = summary("./tests.cmd --module PrivateKey --password root --test j3.Foo#test",
                         "x".repeat(40_000) + "\n" + (1..20).joinToString("\n") { "j3.Foo#test$it :: [FAILED]" })
    assertEquals("tests.cmd --test j3.Foo#test", result.target)
    assertEquals(8, result.failures.size)
    assertTrue(result.partial)
    assertFalse(result.toString().contains("PrivateKey"))
    assertFalse(result.toString().contains("root"))
  }

  @Test
  fun aRevokedSessionSecretNeverBecomesAStoredName() {
    val secret = "0a".repeat(32)
    val result = summary("./tests.cmd --test j3.Example#$secret", "j3.Example#leak$secret :: [FAILED]")
    assertEquals("tests.cmd", result.target)
    assertTrue(result.failures.isEmpty())
    assertEquals("failed", result.outcome)
    assertTrue(result.partial)
  }

  @Test
  fun inconsistentOrOverflowingCountsAreUnknown() {
    for (line in listOf("Results: 1 test, 2 passed, 0 failed, 0 skipped", "Results: 9999999999999 tests, 0 passed, 0 failed, 0 skipped")) {
      assertTrue(summary(output = line).counts.isEmpty())
    }
  }
}
