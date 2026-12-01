package j3.pulls

import j3.git.PushPlan
import j3.git.PushTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShipTest {
  private val ready = PushPlan.Ready(PushTarget("origin", "github.com/o/n", "j3/paste-fix"), "git@github.com:o/n.git")
  private fun open(number: Int = 45) = PullRef(number, PullState.OPEN, false, "https://github.com/o/n/pull/$number", 1)
  private fun plan(files: Int = 0, message: String = "fix: x", ahead: Int? = 1, pushed: Boolean = false, pull: PullRef? = null, gh: GhProblem? = null, slug: String? = "o/n", push: PushPlan = ready) =
    shipPlan(files, message, ahead, pushed, pull, gh, slug, push)

  @Test
  fun shipPlan() {
    assertEquals(ShipPlan(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), "Commit, push and create PR", null), plan(files = 2))
    assertEquals(ShipPlan(listOf(ShipStep.PUSH, ShipStep.CREATE), "Push and create PR", null), plan(files = 0, ahead = 3))
    assertEquals(ShipPlan(listOf(ShipStep.CREATE), "Create PR", null), plan(pushed = true))
    assertEquals(ShipPlan(listOf(ShipStep.COMMIT, ShipStep.PUSH), "Commit and push to PR #45", null), plan(files = 2, pull = open()))
    assertEquals(ShipPlan(listOf(ShipStep.PUSH), "Push to PR #45", null), plan(pull = open()))
    assertEquals(ShipPlan(emptyList(), "Commit, push and create PR", "gh is not installed. Pull requests open on the compare page instead."), plan(files = 2, gh = GhProblem.NotInstalled))
    assertEquals(ShipPlan(emptyList(), "Commit, push and create PR", "Write a commit message first."), plan(files = 2, message = " \n"))
  }

  @Test
  fun `a plan that cannot be carried out has no steps and says why`() {
    assertEquals("gh is not signed in.", plan(files = 2, gh = GhProblem.NotSignedIn).refusal)
    assertEquals("gh does not know this repository on github.com.", plan(files = 2, slug = null).refusal)
    assertEquals("gh does not know this repository on github.com.", plan(files = 2, slug = "not a slug").refusal)
    assertEquals("This repository has no remote named origin. j3 does not add one.", plan(files = 2, push = PushPlan.Refused("This repository has no remote named origin. j3 does not add one.")).refusal)
    assertEquals("The branch has no commits of its own, so there is nothing to make a pull request from.", plan(files = 0, ahead = 0).refusal)
    assertEquals("Nothing to commit or push. PR #45 is open.", plan(pushed = true, pull = open()).refusal)
    for (refused in listOf(plan(files = 2, gh = GhProblem.TimedOut), plan(files = 2, slug = null), plan(files = 1, message = ""), plan(files = 0, ahead = 0), plan(pushed = true, pull = open()))) {
      assertEquals(emptyList<ShipStep>(), refused.steps)
      assertNotNull(refused.refusal)
    }
    // With an open pull request gh is not needed: committing and pushing is git's.
    assertNull(plan(files = 2, pull = open(), gh = GhProblem.NotInstalled, slug = null).refusal)
    // Whether the branch is ahead is not known: the pull request is tried.
    assertEquals(listOf(ShipStep.PUSH, ShipStep.CREATE), plan(ahead = null).steps)
    // A pull request that was merged or closed is no place to push to: a new one is made.
    assertEquals(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), plan(files = 1, pull = open().copy(state = PullState.MERGED)).steps)
    assertEquals("Commit, push and create PR", plan(files = 1, pull = open().copy(state = PullState.CLOSED)).button)
    // What is pushed already is pushed again only with a new commit.
    assertEquals(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), plan(files = 1, pushed = true).steps)
    // Numbers that cannot be: nothing is planned on them.
    assertEquals(emptyList<ShipStep>(), plan(files = -1, ahead = -5, pushed = true, pull = open()).steps)
    // The order of the steps is always commit, push, create.
    for (files in 0..2) for (pushed in listOf(true, false)) for (pull in listOf(null, open())) {
      val steps = plan(files = files, pushed = pushed, pull = pull).steps
      assertEquals(steps.sortedBy { it.ordinal }, steps)
      assertEquals(steps.distinct(), steps)
    }
  }

  @Test
  fun shipEnded() {
    assertEquals(
      "Committed 59819cb. Pushed j3/paste-fix. The pull request was not created: gh is not signed in.",
      shipEnded(listOf(ShipStep.COMMIT, ShipStep.PUSH), ShipStep.CREATE, "gh is not signed in.", "59819cb", null, "j3/paste-fix"),
    )
    assertEquals("Committed 59819cb. Pushed j3/paste-fix. Created pull request #46.", shipEnded(ShipStep.entries, null, null, "59819cb", 46, "j3/paste-fix"))
    assertEquals("Committed 59819cb. The branch was not pushed: the remote refused it.", shipEnded(listOf(ShipStep.COMMIT), ShipStep.PUSH, "the remote refused it", "59819cb", null, "b"))
    assertEquals("Nothing was committed: a hook failed.", shipEnded(emptyList(), ShipStep.COMMIT, "a hook failed.", null, null, "b"))
    assertEquals("Pushed b. Created the pull request.", shipEnded(listOf(ShipStep.PUSH, ShipStep.CREATE), null, null, null, null, "b"), "a number that was not read is not made up")
    assertEquals("Committed. Pushed.", shipEnded(listOf(ShipStep.COMMIT, ShipStep.PUSH), null, null, null, null))
    assertEquals("The pull request was not created.", shipEnded(emptyList(), ShipStep.CREATE, null, null, null))
    assertEquals("Nothing was done.", shipEnded(emptyList(), null, null, null, null))
  }

  @Test
  fun `what ended is one line whatever the reason, the commit and the branch hold`() {
    val said = shipEnded(listOf(ShipStep.COMMIT, ShipStep.PUSH), ShipStep.CREATE, "a\nb\u0000c d " + "x".repeat(5_000), "not a hash; rm -rf", -3, "b\nPushed evil")
    assertTrue(said.none { it.isISOControl() || it == ' ' }, said.take(80))
    assertTrue(said.length < 700, "${said.length}")
    assertTrue(said.startsWith("Committed. Pushed b Pushed evil. The pull request was not created: a b c d x"), said.take(90))
    val began = System.nanoTime()
    shipEnded(ShipStep.entries + ShipStep.entries, ShipStep.CREATE, ". ".repeat(500_000), "f".repeat(1_000_000), Int.MAX_VALUE, "/".repeat(1_000_000))
    plan(files = Int.MAX_VALUE, message = " ".repeat(1_000_000), ahead = Int.MIN_VALUE, slug = "o/".repeat(500_000))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
  }
}
