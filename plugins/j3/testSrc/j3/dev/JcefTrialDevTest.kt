package j3.dev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class JcefTrialDevTest {
  @TempDir lateinit var user: Path

  @Test
  fun onlyTheFiveIsolatedFoldersCanRunTheTrial() {
    val root = Files.createDirectory(user.resolve(".j3-dev-jcef"))
    val paths = listOf("home", "config", "system", "plugins", "log").map { Files.createDirectory(root.resolve(it)) }
    assertTrue(trialFolders(user, paths))
    assertFalse(trialFolders(user, paths.drop(1)))
    for (other in listOf(".j3", ".j3-dev", ".j3-dev-jcef-copy")) {
      val outside = Files.createDirectory(user.resolve(other))
      for (i in paths.indices) assertFalse(trialFolders(user, paths.toMutableList().also { it[i] = outside }))
    }
    assertFalse(trialFolders(user, paths.dropLast(1) + listOf(root.resolve("missing"))))
    assertFalse(trialFolders(user, paths.dropLast(1) + listOf(root.resolve("home/../log"))))
  }

  @Test
  fun rejectLinksInTheTrialAndAtItsRoot() {
    if (System.getProperty("os.name").startsWith("Windows")) return
    val live = Files.createDirectory(user.resolve(".j3"))
    val root = Files.createDirectory(user.resolve(".j3-dev-jcef"))
    val paths = listOf("home", "config", "system", "plugins").map { Files.createDirectory(root.resolve(it)) }
    val log = Files.createSymbolicLink(root.resolve("log"), live)
    assertFalse(trialFolders(user, paths + listOf(log)))
    val other = Files.createDirectory(user.resolve("other"))
    Files.createSymbolicLink(other.resolve(".j3-dev-jcef"), root)
    val extra = Files.createDirectory(root.resolve("other"))
    val real = paths + listOf(extra)
    assertTrue(trialFolders(user, real))
    assertFalse(trialFolders(other, real.map { other.resolve(".j3-dev-jcef").resolve(it.fileName) }))
  }

  @Test
  fun reportOnlyKnownHelperTypesAndSandboxEvidence() {
    val renderer = trialHelper(123, listOf("--type=renderer", "--token=PRIVATE", "--user-data-dir=/PRIVATE"))
    assertEquals("123:renderer", renderer?.tag)
    assertEquals("on", trialSandbox(false, listOfNotNull(renderer)))
    assertEquals("unknown", trialSandbox(null, listOfNotNull(renderer)))
    assertEquals("unknown", trialSandbox(false, emptyList()))
    val disabled = trialHelper(42, listOf("--type=utility", "--no-sandbox", "--token=PRIVATE"))
    assertEquals("off", trialSandbox(false, listOfNotNull(renderer, disabled)))
    assertEquals("off", trialSandbox(true, emptyList()))
    assertEquals(null, trialHelper(43, listOf("--type=PRIVATE")))
    assertEquals(null, trialHelper(43, listOf("--password=PRIVATE")))
  }

  @Test
  fun requireTheButtonAndItsAccessibleNameOnTheSameNode() {
    val button = """{"role":{"value":"button"},"name":{"value":"Trial button"}}"""
    assertTrue(trialButton("""{"nodes":[$button]}"""))
    assertFalse(trialButton("""{"nodes":[{"role":{"value":"button"}},{"name":{"value":"Trial button"}}]}"""))
    assertFalse(trialButton("""{"nodes":[{"ignored":true,"role":{"value":"button"},"name":{"value":"Trial button"}}]}"""))
    assertFalse(trialButton("unreadable"))
  }
}
