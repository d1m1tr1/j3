package j3.workspaces

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.J3Thread
import j3.threads.Scratch
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Task 3 of the workspaces plan: one internal project per workspace, its window showing its own threads. */
class WorkspaceWindowsTest {
  private val home = Path.of("/h/.j3")

  @Test
  fun `the folder of a window names its workspace by the path alone`() {
    assertEquals(DEFAULT_ID, idOfFolder(home, home.resolve("workspace")))
    assertEquals("work", idOfFolder(home, home.resolve("workspaces/work")))
    assertEquals("work", idOfFolder(home, Path.of("/h/.j3/workspaces/work/")))
    // Default's folder is never `workspaces/default`: that name is its record's.
    assertNull(idOfFolder(home, home.resolve("workspaces/default")))
    assertNull(idOfFolder(home, home.resolve("workspaces/Work")))
    assertNull(idOfFolder(home, home.resolve("workspaces/work/inner")))
    assertNull(idOfFolder(home, home.resolve("workspaces/../workspace2")))
    assertNull(idOfFolder(home, home.resolve("workspaces")))
    assertNull(idOfFolder(home, Path.of("/elsewhere/workspaces/work")))
    assertNull(idOfFolder(home, Path.of("/x/project")))
  }

  private fun thread(id: String, project: String) = J3Thread(id, "Title $id", project, "replay", null, ThreadState.IDLE, null, 0, 0)

  @Test
  fun `a window shows the threads of its projects, every thread with no project, and Default those of no workspace`() {
    val work = Workspace("work", "Work", listOf("/p/shared", "/p/work-only"), null)
    val second = Workspace("home", "Home", listOf("/p/shared/"), null)
    val default = Workspace(DEFAULT_ID, DEFAULT_NAME, emptyList(), null)
    val all = listOf(default, work, second)
    val threads = listOf(
      thread("shared", "/p/shared"), thread("work", "/p/work-only"), thread("lost", "/p/in-none"), thread("scratch", "/h/.j3/scratch/a"),
    )
    val noProject = { path: String -> path.startsWith("/h/.j3/scratch/") }
    assertEquals(listOf("shared", "work", "scratch"), threadsIn(threads, work, all, noProject).map { it.id })
    assertEquals(listOf("shared", "scratch"), threadsIn(threads, second, all, noProject).map { it.id })
    assertEquals(listOf("lost", "scratch"), threadsIn(threads, default, all, noProject).map { it.id })
  }

  @Test
  fun `Default's window also has the projects of j3 that are in no workspace, as it has their threads`() {
    val work = Workspace("work", "Work", listOf("/p/a"), null)
    val default = Workspace(DEFAULT_ID, DEFAULT_NAME, listOf("/p/b"), null)
    val all = listOf(default, work)
    val registered = listOf("/p/a", "/p/b/", "/p/c", "/h/.j3/scratch/x")
    val noProject = { path: String -> path.startsWith("/h/.j3/") }
    assertEquals(listOf("/p/b", "/p/c"), projectsOf(default, all, registered, noProject))
    assertEquals(listOf("/p/a"), projectsOf(work, all, registered, noProject))
  }

  @Test
  fun `a thread started in one of two workspaces that share a project shows in both, with one session`() = withTempHome { home ->
    agentTest { background ->
      val project = Files.createDirectories(home.resolve("..").normalize().resolve("${home.fileName}-project")).toString()
      try {
        val store = WorkspaceStore(home, projects = { emptyList() })
        val work = store.create("Work")
        val other = store.create("Home")
        assertTrue(store.addProject(work.id, project))
        assertTrue(store.addProject(other.id, project))
        val threads = ThreadStore()
        // Started from the window of Work.
        val id = threads.create(project, AgentDefinitions.replay.id, null, "New thread").id
        val session = ThreadSession(id, threads, AgentDefinitions.replay, background)
        session.send("count")
        val all = store.list()
        val shownInWork = threadsIn(threads.list(), all.single { it.id == work.id }, all, Scratch::isScratch)
        val shownInOther = threadsIn(threads.list(), all.single { it.id == other.id }, all, Scratch::isScratch)
        assertEquals(listOf(id), shownInWork.map { it.id })
        assertEquals(listOf(id), shownInOther.map { it.id })
        // One thread, one session: both windows read the same one.
        assertEquals(shownInWork.single(), shownInOther.single())
        assertEquals(1, threads.list().size)
        assertFalse(threadsIn(threads.list(), all.single { it.id == DEFAULT_ID }, all, Scratch::isScratch).any { it.id == id })
      }
      finally {
        Path.of(project).toFile().deleteRecursively()
      }
    }
  }

  @Test
  fun `the folders of every workspace are j3's own and no project`() = withTempHome { home ->
    val store = WorkspaceStore(home, projects = { emptyList() })
    val work = store.create("Work")
    val folder = store.folder(work.id)!!
    assertTrue(Scratch.isOwnFolder(folder.toString()))
    assertTrue(Scratch.isScratch(folder.toString()))
    assertTrue(Scratch.isScratch(folder.resolve("inner").toString()))
    assertFalse(Scratch.isScratch(home.resolve("workspacesX").toString()))
  }

  @Test
  fun `a window is a workspace's only when the store opens that very folder for its id`() {
    val work = home.resolve("workspaces/work")
    assertEquals("work", windowWorkspace(home, work) { if (it == "work") work else null })
    // A folder named right whose record is missing or that is a link: the store does not open it, nor is it a window.
    assertNull(windowWorkspace(home, work) { null })
    assertNull(windowWorkspace(home, work) { Path.of("/elsewhere") })
    assertEquals(DEFAULT_ID, windowWorkspace(home, home.resolve("workspace")) { home.resolve("workspace") })
    assertNull(windowWorkspace(home, Path.of("/x/project")) { error("not asked") })
  }

  @Test
  fun `the folder to open is the store's, an unknown workspace opens Default, and a Default the store refuses opens nothing`() {
    val default = home.resolve("workspace")
    val work = home.resolve("workspaces/work")
    val folders = mapOf(DEFAULT_ID to default, "work" to work)
    assertEquals("work" to work, openTarget("work", folders::get))
    assertEquals(DEFAULT_ID to default, openTarget("gone", folders::get))
    assertEquals(DEFAULT_ID to default, openTarget(DEFAULT_ID, folders::get))
    // `workspace` is a link out of the home: refused, and never opened in its place.
    assertNull(openTarget(DEFAULT_ID) { null })
    assertNull(openTarget("gone") { null })
  }
}
