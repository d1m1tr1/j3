package j3

import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * The home of the whole test run: a fresh temporary folder that `j3.home` names for every test of the JVM, so that a
 * default path of the product never resolves to the `.j3` of the user. It is made once, before the first test class,
 * and removed when the run ends. A test may still name a home of its own ([withHome], [withTempHome]): it gets this
 * one back afterwards.
 */
object SuiteHome {
  /** The `.j3` of the user. Never written by a test; only the names of what is in it are listed. */
  val live: Path = Path.of(System.getProperty("user.home"), ".j3")

  /** The names at the top of the `.j3` of the user when the run began. */
  val liveNamesAtStart: List<String> = liveNames()

  val dir: Path = Files.createTempDirectory("j3-suite-home").toRealPath()

  init {
    System.setProperty("j3.test", "true")
    System.setProperty("j3.home", dir.toString())
    Runtime.getRuntime().addShutdownHook(Thread { remove() })
  }

  fun liveNames(): List<String> =
    runCatching { Files.list(live).use { all -> all.map { it.fileName.toString() }.sorted().toList() } }.getOrDefault(emptyList())

  /** What the run made or removed at the top of the `.j3` of the user: nothing, when the tests are as they should be. */
  fun changedInLive(): List<String> = changedNames(liveNamesAtStart, liveNames())

  @OptIn(ExperimentalPathApi::class)
  fun remove() {
    runCatching { dir.deleteRecursively() }
  }
}

/** The names that are in one of the listings only: `+name` for a new one, `-name` for one that is gone. */
fun changedNames(before: List<String>, after: List<String>): List<String> =
  (after - before.toSet()).map { "+$it" } + (before - after.toSet()).map { "-$it" }

/**
 * Found by JUnit itself for every test class of the run (`META-INF/services`, with the runner's
 * `junit.jupiter.extensions.autodetection.enabled`): no test has to ask for it.
 */
class SuiteHomeExtension : BeforeAllCallback {
  init {
    SuiteHome.dir
  }

  override fun beforeAll(context: ExtensionContext) {
    context.root.getStore(ExtensionContext.Namespace.GLOBAL).getOrComputeIfAbsent("j3.suite.home") { SuiteHomeEnd() }
  }
}

/** Closed by JUnit after the last test: the home goes, and a name that appeared in the `.j3` of the user is an error. */
class SuiteHomeEnd : AutoCloseable {
  override fun close() {
    val changed = SuiteHome.changedInLive()
    SuiteHome.remove()
    check(changed.isEmpty()) { "the test run changed the .j3 of the user: $changed" }
  }
}
