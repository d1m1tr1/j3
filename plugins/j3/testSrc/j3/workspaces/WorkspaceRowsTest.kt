package j3.workspaces

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Task 4 of the workspaces plan: what a row of the Workspaces window says (board `Workspaces`, 1). */
class WorkspaceRowsTest {
  private val day = 86_400_000L
  private val now = 100 * day + 3_600_000

  private fun thread(id: String, project: String, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, "Title $id", project, "replay", null, state, null, 0, 0)

  private val noProject = { path: String -> path.startsWith("/s/") }

  @Test
  fun `a row says its projects, its threads and, for a window that is open, what works and waits`() {
    val work = Workspace("work", "Work", listOf("/p/sintick-platform", "/p/sintick-deploy/", "/q/billing"), now - day)
    val home = Workspace("home", "Home", listOf("/p/j3", "/p/MarstekBar"), now - day)
    val scratch = Workspace("scratch", "Scratch", emptyList(), now - 4 * day)
    val all = listOf(Workspace(DEFAULT_ID, DEFAULT_NAME, emptyList(), null), work, home, scratch)
    val threads = listOf(
      thread("a", "/p/sintick-platform", ThreadState.WORKING), thread("b", "/p/sintick-platform", ThreadState.WAITING),
      thread("c", "/q/billing"), thread("d", "/p/j3"), thread("e", "/s/one"),
    )
    val rows = workspaceRows(all, threads, open = setOf("work"), now = now, noProject = noProject)
    assertEquals(listOf("Default", "Work", "Home", "Scratch"), rows.map { it.name })
    val workRow = rows[1]
    assertEquals("sintick-platform · sintick-deploy · billing", workRow.projects)
    assertEquals(1, workRow.working)
    assertEquals("1 waiting for you · 4 threads", workRow.rest)
    assertEquals("Show", workRow.button)
    assertEquals(true, workRow.open)
    assertEquals('W', workRow.mark)
    val homeRow = rows[2]
    assertEquals("j3 · MarstekBar", homeRow.projects)
    assertEquals(0, homeRow.working)
    assertEquals("2 threads · last used yesterday", homeRow.rest)
    assertEquals("Open", homeRow.button)
    val scratchRow = rows[3]
    assertEquals("no projects · threads without a project", scratchRow.projects)
    assertEquals("1 thread · last used 4d ago", scratchRow.rest)
  }

  @Test
  fun `the time of last use is said in words`() {
    assertEquals("last used today", lastUsedWords(now - 3_000, now))
    assertEquals("last used yesterday", lastUsedWords(now - day, now))
    assertEquals("last used 4d ago", lastUsedWords(now - 4 * day - 5, now))
    assertNull(lastUsedWords(null, now))
  }

  @Test
  fun `the foot says agents keep working only while one works`() {
    assertEquals("agents keep working while this window is the only one open", workingNote(listOf(thread("a", "/p", ThreadState.WORKING))))
    assertNull(workingNote(listOf(thread("a", "/p", ThreadState.WAITING), thread("b", "/p"))))
  }

  @Test
  fun `Default's row names the projects of j3 that are in no workspace, as its window has them`() {
    val work = Workspace("work", "Work", listOf("/p/a"), null)
    val all = listOf(Workspace(DEFAULT_ID, DEFAULT_NAME, emptyList(), null), work)
    val rows = workspaceRows(all, emptyList(), open = emptySet(), now = now, noProject = noProject, registered = listOf("/p/a", "/p/left"))
    assertEquals("left", rows[0].projects)
    assertEquals("a", rows[1].projects)
  }

  @Test
  fun `a rename or a delete that did not work says why`() {
    // A name that is taken: the store throws the words of nameProblem.
    assertEquals(
      "Could not rename \"Work\": There is already a workspace named Home.",
      workspaceActionProblem(Result.failure(IllegalArgumentException("There is already a workspace named Home.")), "rename", "Work"),
    )
    // A file that cannot be written or removed.
    assertEquals(
      "Could not delete \"Work\": /h/workspaces/work: Permission denied.",
      workspaceActionProblem(Result.failure(java.io.IOException("/h/workspaces/work: Permission denied")), "delete", "Work"),
    )
    // A rename writes one file whole or none, so false means nothing changed. A delete can stop after it removed some files.
    assertEquals("Could not rename \"Work\": nothing was changed.", workspaceActionProblem(Result.success(false), "rename", "Work"))
    assertEquals(
      "Could not delete \"Work\" completely: j3 could not remove all of it. Some of its files may be gone.",
      workspaceActionProblem(Result.success(false), "delete", "Work"),
    )
    assertNull(workspaceActionProblem(Result.success(true), "delete", "Work"))
  }

  @Test
  fun `the status line shows the failed action even when the workspaces cannot be read`() {
    val action = "Could not delete \"Work\": its window is open."
    val read = workspaceReadProblem(java.nio.file.AccessDeniedException("/h/workspaces"))
    assertEquals("Could not read the workspaces: /h/workspaces.", read)
    assertEquals(action, workspaceStatus(action, read, "j3 1.0"))
    assertEquals(read, workspaceStatus(null, read, "j3 1.0"))
    assertEquals("j3 1.0", workspaceStatus(null, null, "j3 1.0"))
  }

  @Test
  fun `issue 10 - a workspace's thread count leaves the threads of a removed folder out`() {
    val work = Workspace("work", "Work", listOf("/p/shop", "/p/web"), now - day)
    val all = listOf(Workspace(DEFAULT_ID, DEFAULT_NAME, emptyList(), null), work)
    val threads = listOf(thread("a", "/p/shop", ThreadState.WORKING), thread("b", "/p/shop"), thread("c", "/p/web"))
    val rows = workspaceRows(all, threads, open = emptySet(), now = now, noProject = noProject, removed = setOf("/p/shop"))
    assertEquals("web", rows[1].projects)
    assertEquals(0, rows[1].working)
    assertEquals("1 thread · last used yesterday", rows[1].rest)
    assertEquals("0 threads", rows[0].rest)
  }
}
