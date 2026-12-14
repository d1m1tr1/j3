package j3.projects

import j3.withTempHome
import j3.workspaces.DEFAULT_ID
import j3.workspaces.WorkspaceStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** Issue #10, Task 3: the removal of a project and its undo, through the real stores of a temporary home. */
class ProjectRemovalTest {
  /** The three files of a removal; `projects.json` in a folder of its own, so a test can make only it fail. */
  private class Home(val home: Path, failAt: Set<String> = emptySet(), busy: ProjectBusy? = null) {
    val projectsFile: Path = home.resolve("own").resolve("projects.json")
    val projects = J3Projects(projectsFile)
    val store = WorkspaceStore(home, projects = { J3Projects(projectsFile).list() })
    val removed = RemovedProjects(home.resolve("removed-projects.json"))
    /** The steps that were asked to write, in order. */
    val steps = mutableListOf<String>()
    var fail: Set<String> = failAt
    val removal = ProjectRemoval(removed, projects, store, busy = { busy }, beforeWrite = { step ->
      steps += step
      if (step in fail) throw IOException("made to fail at $step")
    })

    fun projectsOf(id: String): List<String> = store.list().single { it.id == id }.projects
  }

  private fun setUp(home: Path, failAt: Set<String> = emptySet(), busy: ProjectBusy? = null): Home {
    val h = Home(home, failAt, busy)
    for (path in listOf("/w/a", "/w/shop", "/w/b")) h.projects.add(path)
    h.store.keepDefault()
    val work = h.store.create("Work").id
    h.store.addProject(work, "/w/b")
    h.store.addProject(work, "/w/shop")
    h.store.addProject(work, "/w/c")
    return h
  }

  @Test
  fun `a removal takes the project out of every record and projects json, and undo puts it back in its place`() = withTempHome { home ->
    val h = setUp(home)
    val result = h.removal.remove("/w/shop", "shop") as RemovalResult.Removed
    assertEquals(listOf("/w/a", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/a", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/shop"), h.removed.list())
    assertEquals(RemovedPlaces("/w/shop", 1, mapOf(DEFAULT_ID to 1, "work" to 1)), result.places)
    // The list first, then Default, then the others by id, then projects.json.
    assertEquals(listOf("list", "workspace $DEFAULT_ID", "workspace work", "projects"), h.steps)

    h.steps.clear()
    assertNull(h.removal.undo(result.places, "shop"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/shop", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(emptyList<String>(), h.removed.list())
    // The other way round: projects.json, the records, the list last.
    assertEquals(listOf("back projects", "back workspace $DEFAULT_ID", "back workspace work", "back list"), h.steps)
  }

  @Test
  fun `a failure at a record takes back what was done before it, and nothing was changed`() = withTempHome { home ->
    val h = setUp(home, failAt = setOf("workspace work"))
    val result = h.removal.remove("/w/shop", "shop")
    assertEquals(RemovalResult.Failed("j3 could not remove shop: the workspace Work could not be written. Nothing was changed.", partly = false), result)
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/shop", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `a projects json that cannot be written puts both records back at their place`() = withTempHome { home ->
    val h = setUp(home)
    val folder = h.projectsFile.parent
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"))
    try {
      val result = h.removal.remove("/w/shop", "shop")
      assertEquals(RemovalResult.Failed("j3 could not remove shop: projects.json could not be written. Nothing was changed.", partly = false), result)
    }
    finally {
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
    }
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/shop", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `a take-back that fails too says the project may still be in some workspaces`() = withTempHome { home ->
    val h = setUp(home, failAt = setOf("projects", "back workspace $DEFAULT_ID"))
    val result = h.removal.remove("/w/shop", "shop")
    assertEquals(RemovalResult.Failed("j3 could not remove shop completely: projects.json could not be written. It may still be in some workspaces.", partly = true), result)
    // What could be taken back was; the list keeps the folder, so its threads stay hidden until it is added again.
    assertEquals(listOf("/w/b", "/w/shop", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/shop"), h.removed.list())
  }

  @Test
  fun `a project at work is not removed, and nothing is written`() = withTempHome { home ->
    val busy = ProjectBusy(listOf("Fix the price feed"), "t1", command = false)
    val h = setUp(home, busy = busy)
    assertEquals(RemovalResult.Busy(busy), h.removal.remove("/w/shop", "shop"))
    assertEquals(emptyList<String>(), h.steps)
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `a project added to a record meanwhile stays after undo, and a deleted workspace is left out`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    // Another window adds a project to Work, renames it, and a third workspace is made and deleted.
    h.store.addProject("work", "/w/other")
    h.store.rename("work", "Work 2")
    assertNull(h.removal.undo(places, "shop"))
    assertEquals(listOf("/w/b", "/w/shop", "/w/c", "/w/other"), h.projectsOf("work"))
    assertEquals("Work 2", h.store.list().single { it.id == "work" }.name)
  }

  @Test
  fun `undo puts it back in the workspaces that are left and says nothing of a deleted one`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    assertTrue(h.store.delete("work"))
    assertNull(h.removal.undo(places, "shop"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf(DEFAULT_ID), h.store.list().map { it.id })
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `a project added again meanwhile makes undo only drop the list entry`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    // Add Project… of another window: projects.json and a record, at the end.
    h.projects.add("/w/shop")
    h.store.addProject(DEFAULT_ID, "/w/shop")
    h.steps.clear()
    assertNull(h.removal.undo(places, "shop"))
    assertEquals(listOf("back list"), h.steps)
    assertEquals(listOf("/w/a", "/w/b", "/w/shop"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/a", "/w/b", "/w/shop"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/c"), h.projectsOf("work"))
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `an undo that fails says so and leaves the threads hidden`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    h.fail = setOf("back workspace work")
    assertEquals("j3 could not put shop back: the workspace Work could not be written.", h.removal.undo(places, "shop"))
    assertEquals(listOf("/w/shop"), h.removed.list())
  }

  @Test
  fun `an index past the end puts the folder at the end`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    h.projects.removeAt("/w/b")
    h.store.removeProjectAt("work", "/w/b")
    h.store.removeProjectAt("work", "/w/c")
    assertNull(h.removal.undo(places.copy(inProjects = 7), "shop"))
    assertEquals(listOf("/w/a", "/w/shop"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/shop"), h.projectsOf("work"))
  }

  @Test
  fun `the stores say where a path was and put it back there`() = withTempHome { home ->
    val h = setUp(home)
    assertEquals(1, h.projects.removeAt("/w/shop/"))
    assertNull(h.projects.removeAt("/w/shop"))
    assertTrue(h.projects.insertAt("/w/shop", 1))
    assertFalse(h.projects.insertAt("/w/shop/", 0))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(1, h.store.removeProjectAt("work", "/w/shop"))
    assertNull(h.store.removeProjectAt("work", "/w/shop"))
    assertNull(h.store.removeProjectAt("nope", "/w/shop"))
    assertTrue(h.store.insertProjectAt("work", "/w/shop", 0))
    assertFalse(h.store.insertProjectAt("work", "/w/shop", 0))
    assertFalse(h.store.insertProjectAt("nope", "/w/shop", 0))
    assertEquals(listOf("/w/shop", "/w/b", "/w/c"), h.projectsOf("work"))
  }

  @Test
  fun `a projects json that cannot be read is not taken for one without the folder`() = withTempHome { home ->
    val h = setUp(home)
    Files.writeString(h.projectsFile, "not json")
    val result = h.removal.remove("/w/shop", "shop")
    assertEquals(RemovalResult.Failed("j3 could not remove shop: projects.json could not be read. Nothing was changed.", partly = false), result)
    assertEquals("not json", Files.readString(h.projectsFile))
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `Codex on 12b6c92239f9 - an undo that fails half way takes back what it put in, and a second undo puts all back`() = withTempHome { home ->
    val h = setUp(home)
    val places = (h.removal.remove("/w/shop", "shop") as RemovalResult.Removed).places
    h.fail = setOf("back workspace work")
    assertEquals("j3 could not put shop back: the workspace Work could not be written.", h.removal.undo(places, "shop"))
    // As removed: in no list but the removed one.
    assertEquals(listOf("/w/a", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/a", "/w/b"), h.projectsOf(DEFAULT_ID))
    assertEquals(listOf("/w/b", "/w/c"), h.projectsOf("work"))
    assertEquals(listOf("/w/shop"), h.removed.list())
    h.fail = emptySet()
    assertNull(h.removal.undo(places, "shop"))
    assertEquals(listOf("/w/a", "/w/shop", "/w/b"), J3Projects(h.projectsFile).list())
    assertEquals(listOf("/w/b", "/w/shop", "/w/c"), h.projectsOf("work"))
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `Codex on 12b6c92239f9 - workspaces that cannot be listed stop the removal before the first write`() = withTempHome { home ->
    val h = setUp(home)
    val folder = home.resolve("workspaces")
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("-wx------"))
    val result = try { h.removal.remove("/w/shop", "shop") } finally { Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------")) }
    assertEquals(RemovalResult.Failed("j3 could not remove shop: the workspaces could not be read. Nothing was changed.", partly = false), result)
    assertEquals(emptyList<String>(), h.steps)
    assertEquals(emptyList<String>(), h.removed.list())
  }

  @Test
  fun `Codex on 12b6c92239f9 - a projects json in a folder that cannot be entered is not taken for one without the folder`() = withTempHome { home ->
    val h = setUp(home)
    val folder = h.projectsFile.parent
    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rw-------"))
    try {
      assertTrue(runCatching { h.projects.has("/w/shop") }.exceptionOrNull() is java.io.IOException)
      assertTrue(runCatching { h.projects.removeAt("/w/shop") }.exceptionOrNull() is java.io.IOException)
    }
    finally {
      Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"))
    }
  }

  @Test
  fun `Codex on 12b6c92239f9 - a workspace name with a line break is one line in the words`() = withTempHome { home ->
    val h = setUp(home)
    h.store.rename("work", "Work\nhere")
    h.fail = setOf("workspace work")
    val result = h.removal.remove("/w/shop", "sh\nop") as RemovalResult.Failed
    assertEquals("j3 could not remove sh op: the workspace Work here could not be written. Nothing was changed.", result.words)
  }

  @Test
  fun `Codex on cd3aa92004cc - a folder made a project of a workspace is in projects json and the record in one step`() = withTempHome { home ->
    val h = setUp(home)
    h.removal.remove("/w/shop", "shop")
    assertTrue(addProjectTo(h.store, "work", "/w/shop/", projects = h.projects, removed = h.removed))
    assertEquals(emptyList<String>(), h.removed.list())
    assertTrue(J3Projects(h.projectsFile).list().contains("/w/shop"))
    assertTrue(h.projectsOf("work").contains("/w/shop"))
  }
}
