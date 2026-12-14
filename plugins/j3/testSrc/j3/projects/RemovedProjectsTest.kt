package j3.projects

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** Issue #10, Task 2: the list of the folders the user took out of j3. */
class RemovedProjectsTest {
  @Test
  fun `an empty home has an empty list`() = withTempHome {
    assertEquals(emptyList<String>(), RemovedProjects().list())
  }

  @Test
  fun `a folder added twice is listed once, and the second add says it was there`() = withTempHome {
    val removed = RemovedProjects()
    assertTrue(removed.add("/w/shop"))
    assertFalse(removed.add("/w/shop"))
    assertEquals(listOf("/w/shop"), RemovedProjects().list())
  }

  @Test
  fun `a folder with two dots or a slash at its end is the same folder`() = withTempHome {
    val removed = RemovedProjects()
    assertTrue(removed.add("/w/x/../shop/"))
    assertFalse(removed.add("/w/shop"))
    assertEquals(listOf("/w/shop"), removed.list())
    assertTrue(removed.drop("/w/shop/"))
    assertFalse(removed.drop("/w/shop"))
    assertEquals(emptyList<String>(), removed.list())
  }

  @Test
  fun `a file that is not JSON reads as empty and a read does not write over it`() = withTempHome { home ->
    Files.createDirectories(home)
    val file = home.resolve("removed-projects.json")
    Files.writeString(file, "not json")
    assertEquals(emptyList<String>(), RemovedProjects().list())
    assertFalse(RemovedProjects().drop("/w/shop"))
    assertEquals("not json", Files.readString(file))
    // The next removal writes it.
    assertTrue(RemovedProjects().add("/w/shop"))
    assertEquals(listOf("/w/shop"), RemovedProjects().list())
  }

  @Test
  fun `a file over 1 MB is not read`() = withTempHome { home ->
    Files.createDirectories(home)
    val file = home.resolve("removed-projects.json")
    Files.writeString(file, "[\"/w/shop\"" + " ".repeat(1 shl 20) + "]")
    assertEquals(emptyList<String>(), RemovedProjects().list())
  }

  @Test
  fun `a link in place of the file is not followed`() = withTempHome { home ->
    Files.createDirectories(home)
    val elsewhere = Files.createTempFile("j3-removed", ".json")
    try {
      Files.writeString(elsewhere, "[\"/w/shop\"]")
      Files.createSymbolicLink(home.resolve("removed-projects.json"), elsewhere)
      assertEquals(emptyList<String>(), RemovedProjects().list())
      assertTrue(RemovedProjects().add("/w/other"))
      // The link itself was replaced: what it led to is as it was.
      assertEquals("[\"/w/shop\"]", Files.readString(elsewhere))
      assertFalse(Files.isSymbolicLink(home.resolve("removed-projects.json")))
      assertEquals(listOf("/w/other"), RemovedProjects().list())
    }
    finally {
      Files.deleteIfExists(elsewhere)
    }
  }

  @Test
  fun `the file is the user's only`() = withTempHome { home ->
    RemovedProjects().add("/w/shop")
    val file = home.resolve("removed-projects.json")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    assertEquals(listOf("removed-projects.json"), Files.list(home).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a thread is hidden by its own folder only, and a thread with no project never`() {
    val removed = setOf("/w/shop")
    assertTrue(hiddenByRemoval("/w/shop", removed))
    assertTrue(hiddenByRemoval("/w/shop/", removed))
    assertFalse(hiddenByRemoval("/w/shop-2", removed))
    assertFalse(hiddenByRemoval("/w/shop/sub", removed))
    assertFalse(hiddenByRemoval(null, removed))
    assertFalse(hiddenByRemoval("/w/shop", emptySet()))
  }

  @Test
  fun `Codex on 33a7b12810fc - a thread folder written with two dots is the removed folder`() {
    assertTrue(hiddenByRemoval("/w/x/../shop", setOf("/w/shop")))
    assertTrue(hiddenByRemoval("/w/./shop/", setOf("/w/shop")))
    assertFalse(hiddenByRemoval("/w/shop/../shop-2", setOf("/w/shop")))
  }

  @Test
  fun `Codex on 33a7b12810fc - a list that would be over 1 MB is not written, and the file stays as it was`() = withTempHome { home ->
    val removed = RemovedProjects()
    removed.add("/w/shop")
    val before = Files.readString(home.resolve("removed-projects.json"))
    assertThrows(java.io.IOException::class.java) { removed.add("/w/" + "x".repeat(1 shl 20)) }
    assertEquals(before, Files.readString(home.resolve("removed-projects.json")))
    assertEquals(listOf("/w/shop"), removed.list())
  }

  private fun thread(id: String, project: String) = j3.threads.J3Thread(id, id, project, "replay", null, sessionId = null, createdAt = 0, updatedAt = 0)

  @Test
  fun `issue 10 Task 4 - the visible threads leave out a removed folder only`() {
    val threads = listOf(thread("a", "/w/shop"), thread("b", "/w/shop-2"), thread("c", "/w/shop/"), thread("d", "/h/.j3/scratch/one"))
    assertEquals(listOf("b", "d"), visibleThreads(threads, setOf("/w/shop")).map { it.id })
    assertEquals(threads, visibleThreads(threads, emptySet()))
  }

  @Test
  fun `issue 10 Task 4 - a link to a hidden thread says where it went`() {
    assertEquals("This thread belongs to shop, which is not in j3 now.", hiddenLinkWords("shop"))
    assertEquals("This thread belongs to sh op, which is not in j3 now.", hiddenLinkWords("sh\nop"))
  }

  @Test
  fun `issue 10 Task 4 - a folder made a project again leaves the list of removed ones, in the same step`() = withTempHome {
    RemovedProjects().add("/w/shop")
    assertTrue(makeProject("/w/shop/"))
    assertEquals(emptyList<String>(), RemovedProjects().list())
    assertEquals(listOf("/w/shop"), J3Projects().list())
    assertFalse(makeProject("/w/shop"))
  }

  @Test
  fun `Codex on 1e34a9dc7559 - a folder that cannot be made a project stays taken out`() = withTempHome { home ->
    RemovedProjects().add("/w/shop")
    Files.writeString(home.resolve("projects.json"), "[]")
    Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("r-x------"))
    try {
      assertTrue(runCatching { makeProject("/w/shop") }.isFailure)
    }
    finally {
      Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwx------"))
    }
    assertEquals(listOf("/w/shop"), RemovedProjects().list())
  }
}
