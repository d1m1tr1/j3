package j3.repos

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Files

class RepoStoreTest {
  private val backend = Repo("/p/s/backend", "/p/s", "backend", RepoKind.SIBLING)
  private val proto = Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", RepoKind.SUBMODULE, parent = "/p/s/backend", initialised = false)
  private val found = ScanResult(listOf(backend, proto), looked = 2000, capped = true)

  @Test
  fun `what a scan found is remembered per project, and read again by another store`() = withTempHome { home ->
    val file = home.resolve("repos.json")
    val store = RepoStore(file)
    assertNull(store.of("/p/s"))
    store.put("/p/s", found)
    store.put("/p/app", ScanResult(listOf(Repo("/p/app", "/p/app", "app", RepoKind.SELF)), 3, capped = false))
    assertEquals(found, RepoStore(file).of("/p/s"))
    assertEquals(setOf("/p/s", "/p/app"), RepoStore(file).all().keys)
    assertFalse(Files.exists(home.resolve("repos.json.tmp")))
    store.forget("/p/s")
    assertNull(RepoStore(file).of("/p/s"))
    assertEquals(listOf("app"), RepoStore(file).of("/p/app")?.repos?.map { it.name })
  }

  @Test
  fun `a project with no repository is remembered as scanned`() = withTempHome { home ->
    val store = RepoStore(home.resolve("repos.json"))
    store.put("/p/plain", ScanResult(emptyList(), 4, capped = false))
    assertEquals(ScanResult(emptyList(), 4, capped = false), store.of("/p/plain"))
  }

  @Test
  fun `an unreadable file is empty, and is left alone until there is something to write`() = withTempHome { home ->
    val file = home.resolve("repos.json")
    Files.writeString(file, "{ not json")
    val store = RepoStore(file)
    assertNull(store.of("/p/s"))
    store.forget("/p/s")
    assertEquals("{ not json", Files.readString(file))
    store.put("/p/s", found)
    assertEquals(found, RepoStore(file).of("/p/s"))
  }

  @Test
  fun `a file of a newer j3 with a kind this one does not know loses that project only`() = withTempHome { home ->
    val file = home.resolve("repos.json")
    Files.writeString(file, """{"version":2,"later":true,"projects":{"/p/a":{"repos":[{"root":"/p/a","name":"a","kind":"SELF"}],"looked":1},"/p/b":{"repos":[{"root":"/p/b","name":"b","kind":"MIRROR"}]}}}""")
    assertEquals(mapOf("/p/a" to ScanResult(listOf(Repo("/p/a", "/p/a", "a", RepoKind.SELF)), 1, capped = false)), RepoStore(file).all())
  }

  @Test
  fun `a project is scanned again at start when its last scan is older than a day, or was never dated`() {
    val day = 24 * 60 * 60 * 1000L
    org.junit.jupiter.api.Assertions.assertTrue(rescanDue(null, now = 5 * day))
    org.junit.jupiter.api.Assertions.assertTrue(rescanDue(3 * day, now = 4 * day + 1))
    assertFalse(rescanDue(3 * day, now = 4 * day))
    assertFalse(rescanDue(3 * day, now = 3 * day + 1000))
    // A clock that went back: the scan is not older than a day.
    assertFalse(rescanDue(3 * day, now = 2 * day))
  }

  @Test
  fun `the time of a scan is kept with it, and a file from before has none`() = withTempHome { home ->
    val file = home.resolve("repos.json")
    val store = RepoStore(file)
    store.put("/p/s", found, scannedAt = 1234L)
    assertEquals(1234L, RepoStore(file).scannedAt("/p/s"))
    assertEquals(found, RepoStore(file).of("/p/s"))
    assertNull(RepoStore(file).scannedAt("/p/other"))
    // A file written before the time was kept: the scan is read, and its time is "never".
    Files.writeString(file, """{"version":1,"projects":{"/p/old":{"repos":[],"looked":3,"capped":false}}}""")
    assertEquals(ScanResult(emptyList(), 3, false), RepoStore(file).of("/p/old"))
    assertNull(RepoStore(file).scannedAt("/p/old"))
  }
}
