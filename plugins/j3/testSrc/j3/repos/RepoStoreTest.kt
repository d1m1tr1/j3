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
}
