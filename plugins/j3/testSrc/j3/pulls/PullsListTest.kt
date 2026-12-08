package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Pull requests window (board `Pulls`, 1 to 3), the pure part. */
class PullsListTest {
  private val now = 1_800_000_000_000L
  private val minute = 60_000L
  private val slug = "you/sintick-platform"

  private fun pull(number: Int, title: String, head: String, draft: Boolean = false, state: PullState = PullState.OPEN, ago: Long? = 2 * 60 * minute) =
    Pull(number, title, state, draft, head, "main", "https://github.com/$slug/pull/$number", ago?.let { now - it })

  @Test
  fun `gh is asked at most once a minute for a project and a choice`() {
    assertTrue(pullsDue(null, now))
    assertFalse(pullsDue(now - 59_000, now))
    assertTrue(pullsDue(now - minute, now))
    // A clock that went back asks again rather than never.
    assertTrue(pullsDue(now + 5 * minute, now))
  }

  @Test
  fun `the rows as the board draws them`() {
    val rows = pullRows(
      listOf(pull(45, "Fix paste into composer", "j3/paste-fix", draft = true), pull(44, "Tidy routes", "j3/routes", ago = 24 * 60 * minute),
             pull(40, "Bump the test runner", "deps/runner", ago = 3 * 24 * 60 * minute)),
      branchThreads = mapOf("j3/paste-fix" to "thread-1"), now = now,
    )
    assertEquals(listOf("#45", "#44", "#40"), rows.map { "#${it.number}" })
    assertEquals(listOf("draft", "open", "open"), rows.map { it.chip })
    assertEquals(listOf(PullTone.DRAFT, PullTone.OPEN, PullTone.OPEN), rows.map { it.tone })
    assertEquals(listOf("j3/paste-fix → main · 2h", "j3/routes → main · 1d", "deps/runner → main · 3d"), rows.map { it.line })
    assertEquals(listOf("thread-1", null, null), rows.map { it.threadId })
    assertEquals("https://github.com/$slug/pull/45", rows[0].url)
    // Merged and closed have their own words and tones; a time that is not known says none.
    val other = pullRows(listOf(pull(41, "a", "x", state = PullState.MERGED, ago = null), pull(12, "b", "y", state = PullState.CLOSED, ago = 30_000)), emptyMap(), now)
    assertEquals(listOf("merged" to PullTone.MERGED, "closed" to PullTone.CLOSED), other.map { it.chip to it.tone })
    assertEquals(listOf("x → main", "y → main · now"), other.map { it.line })
  }

  @Test
  fun `a title or a branch of any shape stays one line`() {
    val row = pullRows(listOf(pull(1, "a\nb" + "x".repeat(2_000), "j3/a‮b")), emptyMap(), now)[0]
    assertTrue(row.title.none { it.isISOControl() } && row.title.length <= 300, row.title)
    assertTrue(row.line.none { it.isISOControl() || it == '‮' }, row.line)
  }

  @Test
  fun `the line under the head, the empty words and the window with no project`() {
    assertEquals("$slug · read just now", pullsHeader(slug, now - 10_000, now))
    assertEquals("$slug · read 2m ago", pullsHeader(slug, now - 2 * minute, now))
    assertEquals("$slug · read 1h ago", pullsHeader(slug, now - 61 * minute, now))
    assertEquals("No open pull requests in $slug.", pullsEmpty(slug, mine = false))
    assertEquals("None of the open pull requests are yours.", pullsEmpty(slug, mine = true))
    assertEquals("Open a thread or pick a project to see its pull requests.", PULLS_NO_PROJECT)
  }

  @Test
  fun `what gh said becomes the window's view`() {
    val json = """[{"number":45,"title":"Fix paste","state":"OPEN","isDraft":true,"headRefName":"j3/paste-fix","baseRefName":"main","url":"https://github.com/$slug/pull/45","updatedAt":"2027-01-15T08:00:00Z"}]"""
    val shown = pullsView(slug, GhResult.Done(json), mine = false, branchThreads = emptyMap(), now = now) as PullsView.Shown
    assertEquals(listOf(45), shown.rows.map { it.number })
    assertEquals(now, shown.readAt)
    val problem = pullsView(slug, GhResult.Problem(GhProblem.NotSignedIn), mine = false, branchThreads = emptyMap(), now = now) as PullsView.Failed
    assertEquals("gh is not signed in.", problem.sentence)
    assertEquals(GhProblem.NotSignedIn, problem.problem)
    // What gh printed that is no list of pull requests is said as one plain sentence, never shown.
    val unread = pullsView(slug, GhResult.Done("{\"oops\":1}"), mine = false, branchThreads = emptyMap(), now = now) as PullsView.Failed
    assertEquals(GH_UNREAD, unread.sentence)
    // No repository on github.com: gh is not asked.
    assertEquals(PullsView.Failed(ghSentence(GhProblem.NotThisRepository), GhProblem.NotThisRepository), pullsView(null, null, false, emptyMap(), now))
    assertNull((pullsView(slug, GhResult.Done("[]"), mine = true, branchThreads = emptyMap(), now = now) as PullsView.Shown).rows.firstOrNull())
  }

  @Test
  fun `with no gh the window offers the compare page of the repository, of the branch in front where there is one`() {
    val none = pullsView(slug, GhResult.Problem(GhProblem.NotInstalled), mine = false, branchThreads = emptyMap(), now = now) as PullsView.Failed
    assertEquals("gh is not installed. Pull requests open on the compare page instead.", none.sentence)
    assertEquals("https://github.com/$slug/compare", none.compare)
    val onBranch = pullsView(slug, GhResult.Problem(GhProblem.NotInstalled), mine = false, branchThreads = emptyMap(), now = now, branch = "j3/paste-fix") as PullsView.Failed
    assertEquals("https://github.com/$slug/compare/j3/paste-fix?expand=1", onBranch.compare)
    // Any other problem offers no page.
    assertNull((pullsView(slug, GhResult.Problem(GhProblem.Network), false, emptyMap(), now, branch = "x") as PullsView.Failed).compare)
  }

  @Test
  fun `the open pull requests read for the window are the pull requests of the threads on their branches`() {
    val pulls = listOf(pull(45, "a", "j3/paste-fix", draft = true), pull(44, "b", "j3/routes"))
    val refs = threadPulls(mapOf("j3/paste-fix" to "t1", "j3/other" to "t2", "j3/routes" to "t3"), pulls, now)
    assertEquals(mapOf("t1" to PullRef(45, PullState.OPEN, true, "https://github.com/$slug/pull/45", now), "t3" to PullRef(44, PullState.OPEN, false, "https://github.com/$slug/pull/44", now)), refs)
  }

  @Test
  fun `Codex on 1d374949ad - once a minute for a project whatever the choice, nothing for a window left, nothing stale shown`() {
    // A read asked for a project, a choice and a shown window runs only while all three still hold.
    assertTrue(pullsStillWanted(PullsAsk("/p", false), PullsAsk("/p", false), visible = true))
    assertFalse(pullsStillWanted(PullsAsk("/p", false), PullsAsk("/q", false), visible = true), "another project now")
    assertFalse(pullsStillWanted(PullsAsk("/p", false), PullsAsk("/p", true), visible = true), "the other choice now")
    assertFalse(pullsStillWanted(PullsAsk("/p", false), PullsAsk("/p", false), visible = false), "the window was hidden")
    assertFalse(pullsStillWanted(PullsAsk("/p", false), null, visible = true))
    // What is shown while a read is due: what was read for this very project and choice, or nothing of another.
    val read = PullsView.Shown(slug, emptyList(), now, false)
    assertEquals(read, pullsMeanwhile(read, askedLately = false))
    assertEquals(PullsView.Waiting, pullsMeanwhile(null, askedLately = false))
    // Nothing read for this choice, and gh was asked for the project less than a minute ago: said so, gh not asked.
    assertEquals(PullsView.Failed(PULLS_TOO_SOON, GhProblem.Other(PULLS_TOO_SOON)), pullsMeanwhile(null, askedLately = true))
    assertEquals("gh was asked less than a minute ago. Refresh in a moment.", PULLS_TOO_SOON)
  }

  @Test
  fun `Codex r2 - a dev home never reaches the user's gh, whatever was set in this run`() {
    // The user's j3: the login environment's PATH, unchanged.
    assertNull(pullsGhPath(devHome = false, devGh = null))
    // A dev home: no gh at all, unless a stand-in of this run is named; then its folder alone.
    assertEquals("", pullsGhPath(devHome = true, devGh = null))
    assertEquals("/Users/u/.j3-dev/fake-gh", pullsGhPath(devHome = true, devGh = java.nio.file.Path.of("/Users/u/.j3-dev/fake-gh/gh")))
  }

  @Test
  fun `Codex r2 - an open chip whose pull request left the open list is no longer said`() {
    val stored = mapOf(
      "t1" to PullRef(45, PullState.OPEN, true, "u45", 1), "t2" to PullRef(41, PullState.MERGED, false, "u41", 1), "t3" to null, "t4" to PullRef(44, PullState.OPEN, false, "u44", 1),
    )
    val pulls = listOf(pull(44, "b", "j3/routes"))
    val after = threadPullsAfter(mapOf("j3/paste-fix" to "t1", "j3/stop" to "t2", "j3/new" to "t3", "j3/routes" to "t4"), stored, pulls, now, whole = true)
    // t1 was open and is in the list no more: merged or closed, not known which; t2 keeps what was read of it; t4 is read anew.
    assertEquals(mapOf("t1" to null, "t4" to PullRef(44, PullState.OPEN, false, "https://github.com/$slug/pull/44", now)), after)
  }

  @Test
  fun `follow-up 1 - a pull request stored after the list was asked is newer than the list, and the refresh leaves it`() {
    // t1's was stored by a run after the list was asked (read at `now`): not in the list yet, and not to be cleared.
    val stored = mapOf("t1" to PullRef(46, PullState.OPEN, false, "u46", now + 5), "t2" to PullRef(45, PullState.OPEN, false, "u45", now - 60_000))
    val after = threadPullsAfter(mapOf("j3/new" to "t1", "j3/old" to "t2"), stored, emptyList(), now, whole = true)
    assertEquals(mapOf("t2" to null), after)
  }

  @Test
  fun `a list that is full clears no thread's pull request`() {
    val stored = mapOf("t1" to PullRef(45, PullState.OPEN, false, "u45", 1))
    val full = (1..LIST_LIMIT).map { pull(100 + it, "p$it", "other/$it") }
    assertEquals(emptyMap<String, PullRef?>(), threadPullsAfter(mapOf("j3/old" to "t1"), stored, full, now, whole = full.size < LIST_LIMIT))
  }

  @Test
  fun `a list that is not full clears a pull request that is gone`() {
    val stored = mapOf("t1" to PullRef(45, PullState.OPEN, false, "u45", 1))
    val part = (1 until LIST_LIMIT).map { pull(100 + it, "p$it", "other/$it") }
    assertEquals(mapOf("t1" to null), threadPullsAfter(mapOf("j3/old" to "t1"), stored, part, now, whole = part.size < LIST_LIMIT))
  }

  @Test
  fun `a read that was dropped does not count as asked`() {
    val asked = HashMap<String, Long>()
    var wanted = true
    // The window leaves the project while git waits: the second "still wanted" check fails.
    assertNull(pullsClaim(asked, "/p", now, { wanted }) { wanted = false; slug })
    assertTrue(asked.isEmpty())
    // The next ask within a minute runs gh.
    wanted = true
    assertEquals(slug, pullsClaim(asked, "/p", now + 1_000, { wanted }) { slug }?.slug)
    assertEquals(now + 1_000, asked["/p"])
    // And now it was asked: a third ask within a minute does not.
    assertNull(pullsClaim(asked, "/p", now + 2_000, { wanted }) { slug })
  }

  @Test
  fun `a project without a repository is not counted as asked`() {
    val asked = HashMap<String, Long>()
    // No slug: the service runs no gh, so nothing is noted.
    assertNull(pullsClaim(asked, "/p", now, { true }) { null }?.slug)
    assertTrue(asked.isEmpty())
    // The repository is there within a minute: gh is asked.
    assertEquals(slug, pullsClaim(asked, "/p", now + 1_000, { true }) { slug }?.slug)
    assertEquals(now + 1_000, asked["/p"])
  }

  @Test
  fun `each message of the window has a heading and a sentence of its own`() {
    val rows = PullsView.Shown(slug, emptyList(), now, mine = false)
    assertEquals(PullsMessage("No project in front", PULLS_NO_PROJECT), pullsMessage(PullsView.Waiting, hasProject = false))
    assertEquals(PullsMessage("Reading the pull requests\u2026", null), pullsMessage(PullsView.Waiting, hasProject = true))
    assertEquals(PullsMessage("No pull requests", "No open pull requests in $slug."), pullsMessage(rows, hasProject = true))
    assertEquals(PullsMessage("No pull requests", "None of the open pull requests are yours."), pullsMessage(rows.copy(mine = true), hasProject = true))
    // A failure has a heading above its sentence.
    val failed = PullsView.Failed("gh is not signed in.", GhProblem.NotSignedIn)
    assertEquals(PullsMessage("gh is not signed in", "gh is not signed in."), pullsMessage(failed, hasProject = true))
    assertEquals(PullsMessage("gh is not installed", "gh is not installed."), pullsMessage(PullsView.Failed("gh is not installed.", GhProblem.NotInstalled), hasProject = true))
    assertEquals(PullsMessage("Could not read the pull requests", "Timed out."), pullsMessage(PullsView.Failed("Timed out.", GhProblem.TimedOut), hasProject = true))
    assertEquals("Could not read the pull requests", pullsMessage(PullsView.Failed("x", GhProblem.Other("x")), hasProject = true)?.heading)
    // Rows have no message.
    assertNull(pullsMessage(rows.copy(rows = listOf(PullRow(1, "open", PullTone.OPEN, "t", "a \u2192 b", "u", null))), hasProject = true))
  }

  @Test
  fun `the choice beside the title says Open or Mine`() {
    assertEquals(listOf("Open", "Mine"), listOf(false, true).map { pullsChoiceLabel(it) })
  }

  @Test
  fun `the second line of a row says its number first, and the state is one word`() {
    val row = PullRow(45, "draft", PullTone.DRAFT, "Fix paste", "j3/paste-fix \u2192 main \u00b7 2h", "u", "t1")
    assertEquals("#45 \u00b7 j3/paste-fix \u2192 main \u00b7 2h", pullLine(row))
    assertEquals(listOf("Open", "Draft", "Merged", "Closed"), listOf(PullTone.OPEN, PullTone.DRAFT, PullTone.MERGED, PullTone.CLOSED).map { pullStateWord(it) })
    assertEquals("Pull request #45, Fix paste, Draft", pullRowSaid(row))
  }
}
