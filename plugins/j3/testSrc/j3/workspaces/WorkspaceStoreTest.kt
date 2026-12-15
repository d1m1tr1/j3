package j3.workspaces

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class WorkspaceStoreTest {
  private fun projectsFile(home: Path, vararg paths: String) {
    Files.createDirectories(home)
    Files.writeString(home.resolve("projects.json"), paths.joinToString(",", "[", "]") { "\"$it\"" })
  }

  @Test
  fun `a home of today reads as Default with every project, and nothing is written`() = withTempHome { home ->
    projectsFile(home, "/x/alpha", "/x/beta", "/x/gamma")
    val store = WorkspaceStore(home)
    assertEquals(listOf(Workspace(DEFAULT_ID, "Default", listOf("/x/alpha", "/x/beta", "/x/gamma"), null)), store.list())
    assertEquals(DEFAULT_ID, store.current().id)
    assertFalse(Files.exists(home.resolve("workspaces")))
    assertFalse(Files.exists(home.resolve("workspace")))
  }

  @Test
  fun `a created workspace is empty, has its own folder, and its record is the user's only`() = withTempHome { home ->
    projectsFile(home, "/x/alpha")
    val store = WorkspaceStore(home)
    val made = store.create(" Home ")
    assertEquals(Workspace("home", "Home", emptyList(), null), made)
    assertTrue(Files.isDirectory(home.resolve("workspaces/home")))
    val record = home.resolve("workspaces/home/workspace.json")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(record)))
    assertEquals(listOf(DEFAULT_ID, "home"), WorkspaceStore(home).list().map { it.id })
    // Nothing is left of the writing.
    assertEquals(listOf("workspace.json"), Files.list(home.resolve("workspaces/home")).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a second workspace of the same name is refused, of a near name gets the next id`(): Unit = withTempHome { home ->
    val store = WorkspaceStore(home)
    store.create("Home")
    val refused = assertThrows(IllegalArgumentException::class.java) { store.create("HOME") }
    assertEquals("There is already a workspace named Home.", refused.message)
    assertEquals("home-2", store.create("Home!").id)
    assertThrows(IllegalArgumentException::class.java) { store.create("default") }
  }

  @Test
  fun `rename, add and remove a project, and the record keeps them`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    val id = store.create("Home").id
    assertTrue(store.rename(id, "Home stuff"))
    assertTrue(store.addProject(id, "/x/beta/"))
    assertTrue(store.addProject(id, "/x/gamma"))
    assertFalse(store.addProject(id, "/x/beta"))
    assertTrue(store.removeProject(id, "/x/gamma/"))
    assertFalse(store.removeProject(id, "/x/gamma"))
    assertEquals(Workspace(id, "Home stuff", listOf("/x/beta"), null), WorkspaceStore(home).list().single { it.id == id })
    assertFalse(store.rename("nope", "Other"))
    assertFalse(store.addProject("nope", "/x/beta"))
  }

  @Test
  fun `Default is written beside the other records, never into the internal folder`() = withTempHome { home ->
    projectsFile(home, "/x/alpha", "/x/beta")
    val store = WorkspaceStore(home)
    assertTrue(store.removeProject(DEFAULT_ID, "/x/alpha"))
    assertTrue(Files.isRegularFile(home.resolve("workspaces/default.json")))
    assertFalse(Files.exists(home.resolve("workspace")))
    assertEquals(listOf("/x/beta"), WorkspaceStore(home).list().single { it.id == DEFAULT_ID }.projects)
  }

  @Test
  fun `remove of a project leaves projects json untouched`() = withTempHome { home ->
    projectsFile(home, "/x/alpha", "/x/beta")
    val before = Files.readString(home.resolve("projects.json"))
    val store = WorkspaceStore(home)
    assertTrue(store.removeProject(DEFAULT_ID, "/x/alpha"))
    val id = store.create("Home").id
    store.addProject(id, "/x/beta")
    store.removeProject(id, "/x/beta")
    assertEquals(before, Files.readString(home.resolve("projects.json")))
  }

  @Test
  fun `the j3 home or a folder in it is never a project of a workspace`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    val id = store.create("Home").id
    assertFalse(store.addProject(id, home.toString()))
    assertFalse(store.addProject(id, home.resolve("scratch/one").toString()))
    assertFalse(store.addProject(id, "relative/path"))
    // A record that names it anyway is read without it.
    Files.writeString(home.resolve("workspaces/home/workspace.json"), """{"id":"home","name":"Home","projects":["$home","/x/beta"]}""")
    assertEquals(listOf("/x/beta"), store.list().single { it.id == id }.projects)
  }

  @Test
  fun `a project folder that is gone stays in the record`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    val id = store.create("Home").id
    assertTrue(store.addProject(id, home.resolveSibling("no-such-folder-of-j3").toString()))
    assertEquals(1, store.list().single { it.id == id }.projects.size)
  }

  @Test
  fun `a broken record is read as absent and not overwritten`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    store.create("Home")
    val record = home.resolve("workspaces/home/workspace.json")
    Files.writeString(record, "not json")
    assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
    assertFalse(store.rename("home", "Other"))
    assertFalse(store.addProject("home", "/x/beta"))
    assertFalse(store.touch("home", 5))
    assertFalse(store.delete("home"))
    // Its folder is still taken.
    assertEquals("home-2", store.create("Home").id)
    assertEquals("not json", Files.readString(record))
  }

  @Test
  fun `a record over 1 MB is read as absent and not overwritten`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    store.create("Home")
    val record = home.resolve("workspaces/home/workspace.json")
    val big = """{"id":"home","name":"Home","projects":["/x/${"b".repeat(1_100_000)}"]}"""
    Files.writeString(record, big)
    assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
    assertFalse(store.addProject("home", "/x/beta"))
    assertEquals(big.length.toLong(), Files.size(record))
  }

  @Test
  fun `a broken Default record reads as the migration and is not overwritten`() = withTempHome { home ->
    projectsFile(home, "/x/alpha")
    Files.createDirectories(home.resolve("workspaces"))
    Files.writeString(home.resolve("workspaces/default.json"), "{")
    val store = WorkspaceStore(home)
    assertEquals(listOf(Workspace(DEFAULT_ID, "Default", listOf("/x/alpha"), null)), store.list())
    assertFalse(store.touch(DEFAULT_ID, 5))
    assertFalse(store.rename(DEFAULT_ID, "Main"))
    assertEquals("{", Files.readString(home.resolve("workspaces/default.json")))
  }

  @Test
  fun `a record whose id is not its folder's, or in a folder that is a link, is not read`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    store.create("Home")
    Files.writeString(home.resolve("workspaces/home/workspace.json"), """{"id":"../x","name":"Home","projects":[]}""")
    val outside = Files.createTempDirectory("j3-outside")
    try {
      Files.writeString(outside.resolve("workspace.json"), """{"id":"away","name":"Away","projects":[]}""")
      Files.createSymbolicLink(home.resolve("workspaces/away"), outside)
      Files.createDirectories(home.resolve("workspaces/Bad Id"))
      Files.writeString(home.resolve("workspaces/Bad Id/workspace.json"), """{"id":"Bad Id","name":"Bad","projects":[]}""")
      assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
      assertFalse(store.delete("away"))
      assertTrue(Files.exists(outside.resolve("workspace.json")))
    }
    finally {
      Files.deleteIfExists(home.resolve("workspaces/away"))
      Files.deleteIfExists(outside.resolve("workspace.json"))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `a workspaces folder that is a link is neither read nor written`() = withTempHome { home ->
    projectsFile(home, "/x/alpha")
    val outside = Files.createTempDirectory("j3-outside")
    try {
      Files.createDirectories(outside.resolve("away"))
      Files.writeString(outside.resolve("away/workspace.json"), """{"id":"away","name":"Away","projects":[]}""")
      Files.createSymbolicLink(home.resolve("workspaces"), outside)
      val store = WorkspaceStore(home)
      assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
      assertFalse(store.touch(DEFAULT_ID, 5))
      assertThrows(IllegalStateException::class.java) { store.create("Home") }
      assertFalse(store.delete("away"))
      assertEquals(listOf("away"), Files.list(outside).use { s -> s.map { it.fileName.toString() }.toList() })
    }
    finally {
      Files.deleteIfExists(home.resolve("workspaces"))
      Files.deleteIfExists(outside.resolve("away/workspace.json"))
      Files.deleteIfExists(outside.resolve("away"))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `the folder to open is never reached through a link`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    store.create("Home")
    assertEquals(home.resolve("workspaces/home"), store.folder("home"))
    assertEquals(home.resolve("workspace"), store.folder(DEFAULT_ID))
    assertNull(store.folder("../x"))
    assertNull(store.folder("gone"))
    val outside = Files.createTempDirectory("j3-outside")
    try {
      Files.createSymbolicLink(home.resolve("workspaces/away"), outside)
      Files.createSymbolicLink(home.resolve("workspace"), outside)
      assertNull(store.folder("away"))
      assertNull(store.folder(DEFAULT_ID))
    }
    finally {
      Files.deleteIfExists(home.resolve("workspaces/away"))
      Files.deleteIfExists(home.resolve("workspace"))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `an update that would make the record over 1 MB is refused and the record kept`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    val id = store.create("Home").id
    assertTrue(store.addProject(id, "/x/beta"))
    val record = home.resolve("workspaces/home/workspace.json")
    val before = Files.readString(record)
    assertFalse(store.addProject(id, "/x/" + "b".repeat(1_100_000)))
    assertEquals(before, Files.readString(record))
    assertEquals(listOf("/x/beta"), store.list().single { it.id == id }.projects)
  }

  @Test
  fun `a missing folder reached through a link to the j3 home is no project`() = withTempHome { home ->
    val outside = Files.createTempDirectory("j3-outside")
    try {
      val alias = Files.createSymbolicLink(outside.resolve("alias"), home)
      val store = WorkspaceStore(home)
      val id = store.create("Home").id
      assertFalse(store.addProject(id, alias.resolve("missing/deeper").toString()))
      assertFalse(store.addProject(id, alias.toString()))
    }
    finally {
      Files.deleteIfExists(outside.resolve("alias"))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `a workspaces folder swapped for a link while a delete runs takes nothing outside`() = withTempHome { home ->
    val outside = Files.createTempDirectory("j3-outside")
    try {
      Files.createDirectories(outside.resolve("home"))
      Files.writeString(outside.resolve("home/workspace.json"), "outside")
      Files.writeString(outside.resolve("home/keep.txt"), "kept")
      val swap = {
        Files.move(home.resolve("workspaces"), home.resolve("moved-workspaces"))
        Files.createSymbolicLink(home.resolve("workspaces"), outside)
        Unit
      }
      val store = WorkspaceStore(home, beforeRemoval = swap)
      store.create("Home")
      assertFalse(store.delete("home"))
      assertEquals("kept", Files.readString(outside.resolve("home/keep.txt")))
      assertEquals("outside", Files.readString(outside.resolve("home/workspace.json")))
    }
    finally {
      Files.deleteIfExists(home.resolve("workspaces"))
      for (name in listOf("home/workspace.json", "home/keep.txt", "home")) Files.deleteIfExists(outside.resolve(name))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `a home swapped for a link after the store was made takes nothing outside on delete`() = withTempHome { home ->
    val outside = Files.createTempDirectory("j3-outside")
    val moved = home.resolveSibling(home.fileName.toString() + "-moved")
    try {
      val store = WorkspaceStore(home)
      store.create("Home")
      Files.createDirectories(outside.resolve("workspaces/home"))
      Files.writeString(outside.resolve("workspaces/home/workspace.json"), """{"id":"home","name":"Home","projects":[]}""")
      Files.move(home, moved)
      Files.createSymbolicLink(home, outside)
      assertFalse(store.delete("home"))
      assertTrue(Files.exists(outside.resolve("workspaces/home/workspace.json")))
    }
    finally {
      if (Files.isSymbolicLink(home)) Files.delete(home)
      if (Files.exists(moved)) Files.move(moved, home)
      for (name in listOf("workspaces/home/workspace.json", "workspaces/home", "workspaces")) Files.deleteIfExists(outside.resolve(name))
      Files.deleteIfExists(outside)
    }
  }

  @Test
  fun `a store made before its home exists deletes once the home is there`() = withTempHome { parent ->
    val home = parent.resolve("later")
    val store = WorkspaceStore(home)
    Files.createDirectories(home)
    val id = store.create("Home").id
    assertTrue(store.delete(id))
    assertFalse(Files.exists(home.resolve("workspaces/home")))
  }

  @Test
  fun `delete of Default is refused`() = withTempHome { home ->
    projectsFile(home, "/x/alpha")
    val store = WorkspaceStore(home)
    assertFalse(store.delete(DEFAULT_ID))
    assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
    assertFalse(store.delete("../workspace"))
  }

  @Test
  fun `delete takes the record and the internal folder, never a project folder`() = withTempHome { home ->
    val project = Files.createDirectories(home.resolveSibling(home.fileName.toString() + "-project"))
    try {
      val store = WorkspaceStore(home)
      val id = store.create("Home").id
      store.addProject(id, project.toString())
      // What the platform keeps of the window, and a link to the project inside the internal folder.
      Files.createDirectories(home.resolve("workspaces/home/.idea"))
      Files.writeString(home.resolve("workspaces/home/.idea/workspace.xml"), "<project/>")
      Files.createSymbolicLink(home.resolve("workspaces/home/link"), project)
      Files.writeString(project.resolve("keep.txt"), "kept")
      assertTrue(store.delete(id))
      assertFalse(Files.exists(home.resolve("workspaces/home")))
      assertEquals("kept", Files.readString(project.resolve("keep.txt")))
      assertEquals(listOf(DEFAULT_ID), store.list().map { it.id })
    }
    finally {
      Files.deleteIfExists(project.resolve("keep.txt"))
      Files.deleteIfExists(project)
    }
  }

  @Test
  fun `the workspace set current last is current, whatever the clock says`() = withTempHome { home ->
    val store = WorkspaceStore(home, clock = { 1000L })
    val a = store.create("A").id
    val b = store.create("B").id
    assertTrue(store.setCurrent(a))
    // Another store of the same home, with a clock behind.
    assertTrue(WorkspaceStore(home, clock = { 5L }).setCurrent(b))
    assertEquals(b, store.current().id)
    assertEquals(b, WorkspaceStore(home, clock = { Long.MAX_VALUE }).current().id)
    assertEquals(b, WorkspaceStore(home, clock = { 0L }).current().id)
    val record = home.resolve("workspaces/current.json")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(record)))
  }

  @Test
  fun `a time of use never chooses the current workspace`() = withTempHome { home ->
    val store = WorkspaceStore(home, clock = { 1000L })
    val a = store.create("A").id
    val b = store.create("B").id
    assertTrue(store.setCurrent(b))
    Files.writeString(home.resolve("workspaces/a/workspace.json"), """{"id":"a","name":"A","projects":[],"lastUsed":${Long.MAX_VALUE}}""")
    assertEquals(b, store.current().id)
    assertEquals(Long.MAX_VALUE, store.list().single { it.id == a }.lastUsed)
    assertTrue(store.touch(a, 2000))
    assertEquals(b, store.current().id)
  }

  @Test
  fun `the current workspace is Default before any is set, and when the one set is gone or the record broken`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    assertEquals(DEFAULT_ID, store.current().id)
    val home2 = store.create("Home").id
    val work = store.create("Work").id
    assertTrue(store.setCurrent(home2))
    assertTrue(store.touch(work, System.currentTimeMillis() + 10_000))
    assertTrue(store.setCurrent(work))
    assertEquals(work, WorkspaceStore(home).current().id)
    assertTrue(store.delete(work))
    assertEquals(DEFAULT_ID, store.current().id)
    assertFalse(store.setCurrent("gone"))
    assertTrue(store.setCurrent(home2))
    Files.writeString(home.resolve("workspaces/current.json"), "../x")
    assertEquals(DEFAULT_ID, store.current().id)
  }

  @Test
  fun `a workspace can be created empty and named for the menu`() = withTempHome { home ->
    val store = WorkspaceStore(home)
    val made = store.create("Weekend")
    assertTrue(store.setCurrent(made.id))
    assertEquals("Weekend", store.current().name)
    assertTrue(store.current().projects.isEmpty())
    assertNull(store.list().single { it.id == DEFAULT_ID }.lastUsed)
  }
  @Test
  fun `Default is kept as it was at the first start with workspaces, so a project added later goes only where it was added`() = withTempHome { home ->
    projectsFile(home, "/x/alpha")
    val store = WorkspaceStore(home)
    assertTrue(store.keepDefault())
    // Kept once: a second call writes nothing.
    assertFalse(store.keepDefault())
    // A project added in another workspace is in `projects.json` too, and does not come into Default.
    projectsFile(home, "/x/alpha", "/x/beta")
    assertEquals(listOf("/x/alpha"), store.list().single { it.id == DEFAULT_ID }.projects)
    // Nothing else was written: no folder of a workspace, no current workspace.
    assertEquals(listOf("default.json"), Files.list(home.resolve("workspaces")).use { s -> s.map { it.fileName.toString() }.toList() })
  }
}
