package j3.pulls

import j3.git.PushPlan
import j3.git.PushTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** `Commit & PR` and the Changes › Pull request block (boards `Ship` 1–3, `Pulls` 4), the pure part. */
class ShipSheetTest {
  private val now = 1_800_000_000_000L
  private val slug = "you/sintick-platform"
  private val ready = PushPlan.Ready(PushTarget("origin", "https://github.com/$slug.git", "j3/paste-fix"), "https://github.com/$slug.git")

  @Test
  fun `the repository of a dev run may be named beside its stand-in, and outside a dev home that is never read`() {
    assertEquals("dev/repo", shipSlug(devHome = true, readDev = { "dev/repo\n" }) { "you/real" })
    // Outside a dev home the stand-in's file is never looked at, whatever it would say.
    assertEquals("you/real", shipSlug(devHome = false, readDev = { error("read outside a dev home") }) { "you/real" })
    // A dev home without the file, or with one that names no repository: origin's, as anywhere.
    assertEquals("you/real", shipSlug(devHome = true, readDev = { null }) { "you/real" })
    assertEquals("you/real", shipSlug(devHome = true, readDev = { "../../etc" }) { "you/real" })
    assertEquals(null, shipSlug(devHome = false, readDev = { "dev/repo" }) { null })
    assertEquals("slug", DEV_SLUG_FILE)
  }

  @Test
  fun `the Pull request block, as the boards draw it`() {
    assertEquals(PullBlock(null, null, "base main", "Push & create PR…", null, null), pullBlock(null, asked = false, base = "main", now = now))
    assertEquals(PullBlock(null, null, "none yet · base main", "Push & create PR…", null, null), pullBlock(null, asked = true, base = "main", now = now))
    val open = PullRef(45, PullState.OPEN, false, "https://github.com/$slug/pull/45", now - 120_000)
    assertEquals(PullBlock("#45 open", PullTone.OPEN, "base main", null, open.url, "read 2m ago"), pullBlock(open, asked = true, base = "main", now = now))
    // One that was merged or closed takes no more commits: a new one can be made.
    val merged = PullRef(41, PullState.MERGED, false, "https://github.com/$slug/pull/41", now)
    assertEquals(PullBlock("#41 merged", PullTone.MERGED, "base main", "Push & create PR…", merged.url, "read just now"), pullBlock(merged, asked = true, base = "main", now = now))
  }

  @Test
  fun `the sheet says everything it will do before it does it`() {
    val plan = shipPlan(2, "fix: keep the file name of a pasted image\n\nThe composer dropped the name.", ahead = 1, pushed = false, pull = null, gh = null, slug = slug, push = ready)
    val sheet = shipSheet(plan, files = 2, message = "fix: keep the file name of a pasted image\n\nThe composer dropped the name.", threadTitle = "Fix paste", branch = "j3/paste-fix", pushTo = ready, slug = slug, base = "main")
    assertEquals("Commit, push and create a pull request", sheet.heading)
    assertEquals("2 files · fix: keep the file name of a pasted image", sheet.commitLine)
    assertEquals("j3/paste-fix → origin · github.com/you/sintick-platform", sheet.pushLine)
    assertEquals("in you/sintick-platform · into main", sheet.pullLine)
    assertEquals("fix: keep the file name of a pasted image", sheet.title)
    assertEquals("The composer dropped the name.", sheet.body)
    assertEquals("Commit, push and create PR", sheet.button)
    assertNull(sheet.refusal)
    // Pushed already, nothing to commit: only the pull request; a local push address is shown as it is.
    val local = PushPlan.Ready(PushTarget("origin", "/Users/u/.j3-dev/bare.git", "j3/x"), "/Users/u/.j3-dev/bare.git")
    val create = shipSheet(shipPlan(0, "", 2, true, null, null, slug, local), 0, "", "Fix paste", "j3/x", local, slug, "main")
    assertEquals("Create a pull request", create.heading)
    assertEquals(null to null, create.commitLine to create.pushLine)
    assertEquals("Fix paste", create.title)
    // An open pull request takes the commit and the push.
    val open = PullRef(45, PullState.OPEN, false, "u", now)
    val toOpen = shipSheet(shipPlan(1, "fix: y", 1, true, open, null, slug, ready), 1, "fix: y", "T", "j3/paste-fix", ready, slug, "main")
    assertEquals("Commit and push to pull request #45", toOpen.heading)
    assertEquals("1 file · fix: y", toOpen.commitLine)
    assertEquals(null, toOpen.pullLine)
    assertEquals("Commit and push to PR #45", toOpen.button)
    val noMessage = shipSheet(shipPlan(2, "", 1, false, null, null, slug, ready), 2, "", "T", "j3/paste-fix", ready, slug, "main")
    assertEquals(SHIP_NO_MESSAGE, noMessage.refusal)
    // No message yet: the files alone, no dot after them.
    assertEquals("2 files", noMessage.commitLine)
  }

  @Test
  fun `while it runs, what is done and what runs now`() {
    assertEquals(listOf(true to "Committed 59819cb", true to "Pushed j3/paste-fix", null to "Creating the pull request"),
                 shipProgress(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), listOf(ShipStep.COMMIT, ShipStep.PUSH), "59819cb", "j3/paste-fix"))
    assertEquals(listOf(null to "Committing"), shipProgress(listOf(ShipStep.COMMIT, ShipStep.PUSH), emptyList(), null, "b"))
    assertEquals(listOf(null to "Pushing b"), shipProgress(listOf(ShipStep.PUSH), emptyList(), null, "b"))
  }

  @Test
  fun `the steps run in order, the first that fails ends the run, and only what is left is offered`() {
    val ran = ArrayList<ShipStep>()
    val seen = ArrayList<List<ShipStep>>()
    val end = runShip(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), { step ->
      ran += step
      when (step) {
        ShipStep.COMMIT -> StepEnd.Done(commit = "59819cb")
        ShipStep.PUSH -> StepEnd.Done()
        ShipStep.CREATE -> StepEnd.Failed("gh is not signed in.")
      }
    }) { seen += it }
    assertEquals(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), ran)
    assertEquals(listOf(emptyList(), listOf(ShipStep.COMMIT), listOf(ShipStep.COMMIT, ShipStep.PUSH)), seen)
    assertEquals(listOf(ShipStep.CREATE), end.left)
    assertEquals("Committed 59819cb. Pushed j3/paste-fix. The pull request was not created: gh is not signed in.", end.sentence("j3/paste-fix"))
    assertEquals("Create PR", shipButton(end.left))
    // A push that fails: nothing after it runs.
    val ran2 = ArrayList<ShipStep>()
    val pushFailed = runShip(listOf(ShipStep.PUSH, ShipStep.CREATE), { ran2 += it; if (it == ShipStep.PUSH) StepEnd.Failed("rejected") else StepEnd.Done() }) {}
    assertEquals(listOf(ShipStep.PUSH), ran2)
    assertEquals(listOf(ShipStep.PUSH, ShipStep.CREATE), pushFailed.left)
    assertEquals("Push and create PR", shipButton(pushFailed.left))
    // All of it.
    val all = runShip(listOf(ShipStep.CREATE), { StepEnd.Done(number = 46) }) {}
    assertEquals(emptyList<ShipStep>(), all.left)
    assertEquals(46, all.number)
    assertEquals("Created pull request #46.", all.sentence("b"))
  }

  @Test
  fun `the pull request of a branch, from gh's list of every state`() {
    fun p(n: Int, state: PullState, head: String = "j3/x") = Pull(n, "t", state, false, head, "main", "https://github.com/$slug/pull/$n", null)
    assertEquals(PullRef(45, PullState.OPEN, false, "https://github.com/$slug/pull/45", now), branchPull(listOf(p(41, PullState.CLOSED), p(45, PullState.OPEN), p(43, PullState.MERGED)), "j3/x", now))
    assertEquals(43, branchPull(listOf(p(41, PullState.CLOSED), p(43, PullState.MERGED)), "j3/x", now)?.number)
    assertNull(branchPull(listOf(p(41, PullState.OPEN, head = "other")), "j3/x", now))
    assertNull(branchPull(emptyList(), "j3/x", now))
  }

  @Test
  fun `Codex on 74e9d1aa7a - a step that throws ends the run with a plain sentence, and nothing after it runs`() {
    val ran = ArrayList<ShipStep>()
    val end = runShip(listOf(ShipStep.COMMIT, ShipStep.PUSH, ShipStep.CREATE), { step ->
      ran += step
      if (step == ShipStep.PUSH) throw IllegalArgumentException("not a title") else StepEnd.Done(commit = "abc1234")
    }) {}
    assertEquals(listOf(ShipStep.COMMIT, ShipStep.PUSH), ran)
    assertEquals(ShipStep.PUSH, end.failed)
    assertEquals(SHIP_STEP_BROKE, end.reason)
    assertEquals(listOf(ShipStep.PUSH, ShipStep.CREATE), end.left)
  }

  @Test
  fun `Codex on 74e9d1aa7a - a run of what was left says what the earlier run did too`() {
    val first = ShipEnd(listOf(ShipStep.COMMIT, ShipStep.PUSH), ShipStep.CREATE, "gh is not signed in.", "59819cb", null, listOf(ShipStep.CREATE))
    val again = ShipEnd(emptyList(), ShipStep.CREATE, "GitHub could not be reached.", null, null, listOf(ShipStep.CREATE))
    assertEquals("Committed 59819cb. Pushed b. The pull request was not created: GitHub could not be reached.", continued(first, again).sentence("b"))
    val done = ShipEnd(listOf(ShipStep.CREATE), null, null, null, 46, emptyList())
    assertEquals("Committed 59819cb. Pushed b. Created pull request #46.", continued(first, done).sentence("b"))
  }

  @Test
  fun `Codex on 74e9d1aa7a - the title gh gets is one line of the right length, and the repository is that of the very address pushed to`() {
    assertEquals("fix: a b", shipTitle("fix:\ta\nb"))
    assertEquals(300, shipTitle("x".repeat(5_000)).length)
    assertEquals("", shipTitle(" \t "))
    assertEquals("you/sintick-platform", slugForPush(devHome = false, readDev = { error("never") }, address = "git@github.com:you/sintick-platform.git"))
    assertEquals(null, slugForPush(devHome = false, readDev = { "dev/repo" }, address = "/Users/u/.j3-dev/bare.git"))
    assertEquals("dev/repo", slugForPush(devHome = true, readDev = { "dev/repo" }, address = "/Users/u/.j3-dev/bare.git"))
    // Always pushed before a pull request is made: what a tracking ref says is not taken for j3's own push.
    assertEquals(listOf(ShipStep.PUSH, ShipStep.CREATE), shipPlan(0, "", 2, pushed = false, pull = null, gh = null, slug = slug, push = ready).steps)
  }

  @Test
  fun `the base of a pull request is the one chosen, else the repository's own default branch as git knows it, never a guess`() {
    assertEquals("release", pullBase(chosen = "release", originHead = "origin/main"))
    assertEquals("trunk", pullBase(chosen = null, originHead = "origin/trunk"))
    assertEquals("develop", pullBase(chosen = " ", originHead = "refs/remotes/origin/develop"))
    // Nothing known: no base, and the sheet says so rather than send it to a branch that may not be there.
    assertEquals(null, pullBase(chosen = null, originHead = null))
    assertEquals(null, pullBase(chosen = null, originHead = "origin/"))
    assertEquals(null, pullBase(chosen = null, originHead = "origin/-x"))
    assertEquals("j3 cannot tell which branch the pull request goes into: the repository names no default branch. Choose a base for the thread first.", SHIP_NO_BASE)
  }
}
