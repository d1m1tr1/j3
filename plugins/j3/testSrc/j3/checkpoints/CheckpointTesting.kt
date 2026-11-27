package j3.checkpoints

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import java.nio.file.Files
import java.nio.file.Path

/** The checkout that lies around the folders tests work in, if there is one: under Bazel the platform checkout. */
internal fun enclosingCheckout(): Path? {
  val starts = listOfNotNull(System.getProperty("java.io.tmpdir"), System.getProperty("user.dir"), System.getenv("TEST_TMPDIR"))
  for (start in starts) {
    var folder: Path? = try { Path.of(start).toRealPath() } catch (_: Exception) { null }
    while (folder != null) {
      if (Files.isDirectory(folder.resolve(".git").resolve("objects"))) return folder
      folder = folder.parent
    }
  }
  return null
}

/** How many loose objects the checkout around the tests has, as `git count-objects` says it. Null when there is none. Reads only. */
internal fun enclosingLooseObjects(): String? {
  val checkout = enclosingCheckout() ?: return null
  val process = ProcessBuilder("git", "--git-dir=${checkout.resolve(".git")}", "count-objects").redirectErrorStream(true).start()
  val said = process.inputStream.bufferedReader().readText().trim()
  check(process.waitFor() == 0) { "git count-objects failed: $said" }
  return said.substringBefore(' ')
}

/**
 * A test of snapshots: [block] runs with a temporary j3 home, and afterwards the checkout around the tests must hold
 * the objects it held before. A snapshot that went to another repository than its own shows here.
 */
internal fun <T> checkpointTest(block: (Path) -> T): T {
  val before = enclosingLooseObjects()
  try {
    return withTempHome(block)
  }
  finally {
    assertEquals(before, enclosingLooseObjects(), "a test wrote objects into the checkout around it: ${enclosingCheckout()}")
  }
}

/** What `git cat-file blob` gives for [spec], byte for byte. The command names its repository. */
internal fun blob(repo: Path, spec: String): ByteArray {
  val process = ProcessBuilder("git", "--git-dir=${repo.resolve(".git")}", "--work-tree=$repo", "cat-file", "blob", spec)
    .directory(repo.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start()
  val bytes = process.inputStream.readAllBytes()
  check(process.waitFor() == 0) { "git cat-file blob $spec failed" }
  return bytes
}
