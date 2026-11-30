package j3

import java.nio.file.Files
import java.nio.file.Path

/** Locations of everything j3 keeps outside a repository. All of it lives under one home folder. */
object J3Paths {
  /** What [home] throws with in a test that has no home of its own. */
  const val NO_TEST_HOME = "j3.home is not set in a test"

  /**
   * `~/.j3`, or the value of the `j3.home` system property when set (used by tests and dev runs). This is the one
   * place that names the home of the user. In a test ([inTest]) it never does: see [homeFor].
   */
  fun home(): Path = homeFor(System.getProperty("j3.home"), System.getProperty("user.home"), inTest())

  /**
   * The home for the `j3.home` property [override] of a user whose folder is [userHome]. In a [test] there is no
   * default: an [override] that is missing, or that lies in the `.j3` of the user (also through a link), is an
   * [IllegalStateException] with [NO_TEST_HOME], so that a test which forgot its folder fails instead of writing
   * where the user works. Outside tests nothing is read from the disk here.
   */
  fun homeFor(override: String?, userHome: String, test: Boolean): Path {
    val live = Path.of(userHome, ".j3")
    if (!test) return if (override.isNullOrBlank()) live else Path.of(override)
    check(!override.isNullOrBlank()) { NO_TEST_HOME }
    return checked(Path.of(override), userHome, test = true)
  }

  /**
   * [path], which the product is about to use as a folder of its own. In a [test] one that lies in the `.j3` of the
   * user of [userHome] is an [IllegalStateException] with [NO_TEST_HOME]; outside tests nothing is looked at.
   */
  fun checked(path: Path, userHome: String = System.getProperty("user.home"), test: Boolean = inTest()): Path {
    if (test) check(!insideLive(path, userHome)) { NO_TEST_HOME }
    return path
  }

  /**
   * Whether [path] is the `.j3` of the user of [userHome] or lies in it: as it is written, and with every link
   * resolved before two dots are, since `link/..` is the folder above what the link leads to. Capitals and small
   * letters are not told apart: the disk of a Mac does not tell them apart either. Reads the disk: for tests only.
   */
  fun insideLive(path: Path, userHome: String): Boolean {
    val live = Path.of(userHome, ".j3")
    fun folded(it: Path) = Path.of(it.toString().lowercase())
    val named = listOf(path.toAbsolutePath().normalize(), real(path)).map(::folded)
    val lives = listOf(live.toAbsolutePath().normalize(), real(live)).map(::folded)
    return named.any { name -> lives.any { name.startsWith(it) } }
  }

  /**
   * Whether this is a test run: the `j3.test` property that the tests' own listener sets, or the property the test
   * runner of the platform sets before the first test. Neither is ever set in the app.
   */
  fun inTest(): Boolean = testMarker(System.getProperty("j3.test"), System.getProperty("idea.is.unit.test"))

  fun testMarker(j3Test: String?, unitTest: String?): Boolean = j3Test.toBoolean() || unitTest.toBoolean()

  /**
   * [path] with every link resolved, as far as it exists; the part that does not exist is kept as written. The part
   * that exists is asked of the disk as it is written, two dots and all: they are resolved after the links before them.
   */
  private fun real(path: Path): Path {
    val absolute = path.toAbsolutePath()
    var existing: Path? = absolute
    while (existing != null && !Files.exists(existing)) existing = existing.parent
    val base = existing ?: return absolute.normalize()
    val resolved = runCatching { base.toRealPath() }.getOrDefault(base.normalize())
    return if (base == absolute) resolved else resolved.resolve(base.relativize(absolute)).normalize()
  }

  fun worktrees(): Path = home().resolve("worktrees")

  fun scratch(): Path = home().resolve("scratch")

  /** The folder of the single internal project that the j3 window is opened on. */
  fun workspace(): Path = home().resolve("workspace")

  fun threads(): Path = home().resolve("threads")

  /** The commands of cards on their way to the terminal that runs them: each in a file of its own, for a moment. */
  fun run(): Path = home().resolve("run")

  /** Downloaded agent adapters, one folder per agent and version. */
  fun agents(): Path = home().resolve("agents")

  /**
   * Where cloned projects go when nothing else is said: `~/j3-projects`. In a test it is a folder of the test's
   * home, never one of the user.
   */
  fun cloned(): Path = clonedFor(System.getProperty("user.home"), inTest()) { home() }

  fun clonedFor(userHome: String, test: Boolean, home: () -> Path): Path =
    if (test) home().resolve("j3-projects") else Path.of(userHome, "j3-projects")
}
