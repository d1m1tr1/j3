package j3.talk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
@org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
class GhWaitProbeTest {
  @Test
  fun ghWaitProbeExecutesFakeGhProcessForRunChecksReleaseAndErrors() {
    val dir = Files.createTempDirectory("j3gh")
    try {
      val fakeGh = dir.resolve("gh")
      Files.writeString(
        fakeGh,
        """
        #!/bin/sh
        case "$*" in
          *"actions/runs/10/jobs"*)
            echo '{"jobs":[{"name":"build","conclusion":"success"},{"name":"lint","conclusion":"failure"}]}'
            ;;
          *"actions/runs/10"*)
            echo '{"status":"completed","conclusion":"failure","run_attempt":1,"html_url":"https://github.com/acme/shop/actions/runs/10"}'
            ;;
          *"actions/runs/20"*)
            echo '{"status":"in_progress","run_attempt":2,"html_url":"https://github.com/acme/shop/actions/runs/20"}'
            ;;
          *"pulls/45"*)
            echo '{"head":{"sha":"abc123"},"html_url":"https://github.com/acme/shop/pull/45"}'
            ;;
          *"commits/abc123/check-runs"*)
            echo '{"check_runs":[{"name":"ci","status":"completed","conclusion":"success"}]}'
            ;;
          *"releases/tags/v0.1.8"*)
            echo '{"draft":false,"html_url":"https://github.com/acme/shop/releases/tag/v0.1.8"}'
            ;;
          *"releases/tags/v0.9.0"*)
            echo "HTTP 404: Not Found" >&2
            exit 1
            ;;
          *"actions/runs/401"*)
            echo "You are not logged into any GitHub hosts. Run gh auth login." >&2
            exit 1
            ;;
          *)
            exit 1
            ;;
        esac
        """.trimIndent(),
      )
      Files.setPosixFilePermissions(fakeGh, PosixFilePermissions.fromString("rwxr-xr-x"))
      val runner: (List<String>) -> GhCommandOutput? = { runGhProcess(it, executable = fakeGh.toString()) }

      val runFail = ghWaitProbe("acme/shop", WaitKind.RUN, "10", "1", runner) as WaitProbe.Completed
      assertEquals(WaitOutcome.FAILED, runFail.outcome)
      assertEquals(listOf("lint"), runFail.failedNames)

      val rerun = ghWaitProbe("acme/shop", WaitKind.RUN, "20", "1", runner) as WaitProbe.Changed
      assertEquals(WaitOutcome.RERUN, rerun.outcome)

      val checksPass = ghWaitProbe("acme/shop", WaitKind.CHECKS, "45", "abc123", runner) as WaitProbe.Completed
      assertEquals(WaitOutcome.PASSED, checksPass.outcome)

      val newCommit = ghWaitProbe("acme/shop", WaitKind.CHECKS, "45", "oldsha", runner) as WaitProbe.Changed
      assertEquals(WaitOutcome.NEW_COMMIT, newCommit.outcome)

      val relPub = ghWaitProbe("acme/shop", WaitKind.RELEASE, "v0.1.8", null, runner) as WaitProbe.Completed
      assertEquals(WaitOutcome.PASSED, relPub.outcome)

      val relWait = ghWaitProbe("acme/shop", WaitKind.RELEASE, "v0.9.0", null, runner)
      assertTrue(relWait is WaitProbe.StillRunning)

      val authLost = ghWaitProbe("acme/shop", WaitKind.RUN, "401", null, runner)
      assertTrue(authLost is WaitProbe.AuthLost)
    }
    finally {
      dir.deleteRecursively()
    }
  }
}
