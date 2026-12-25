package j3.agents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.deleteRecursively

/*
 * The PATH of the user's login shell. An app started from the Dock gets launchd's short PATH, and the agents the
 * user installed (`~/.local/bin/claude`, `agy`, `npx` of Homebrew) are not on it. j3 asks the login shell once at
 * start for its PATH, and for nothing else: the shell writes PATH into a file of j3's, and only that is read.
 */

/** How long the login shell may take to print its PATH. */
const val LOGIN_PATH_LIMIT_MS: Long = 5_000

/** How much of the file the shell writes PATH into is read. */
private const val READ_LIMIT = 64 * 1024

/** What the shell runs: PATH into the file named by its `$0`, then it waits as `sleep` to be stopped. */
private const val WRITE_PATH = "printf '%s' \"\$PATH\" > \"\$0.part\" && /bin/mv -f \"\$0.part\" \"\$0\" && exec /bin/sleep 60"

/** How often the file is looked for, and what the shell started is noted. */
private const val LOOK_MS = 20L

/**
 * The PATH of the login shell [shell]: `<shell> -l -c` with a command that writes PATH into a file of j3's own, and
 * nothing else is read. What the shell and its profile print is dropped unread, and the shell is sent nothing. The
 * shell then waits as `sleep`, so that what its profile started is still in its group: all of it is stopped once
 * the file is there, or after [limitMs]. Null when the shell is not there, gave no PATH in time, or is not of the
 * `sh` family (`$0` names the file).
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
fun readLoginPath(shell: String, limitMs: Long = LOGIN_PATH_LIMIT_MS): String? {
  if (!shell.startsWith("/") || !Files.isExecutable(Path.of(shell))) return null
  val folder = try { Files.createTempDirectory("j3-login-path") } catch (_: IOException) { return null }
  val file = folder.resolve("path")
  try {
    val (launch, grouped) = j3.git.inOwnGroup(listOf(shell, "-l", "-c", WRITE_PATH, file.toString()))
    val home = Path.of(System.getProperty("user.home"))
    val builder = ProcessBuilder(launch).directory(home.toFile().takeIf { it.isDirectory })
      .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
    val process = try {
      builder.start()
    }
    catch (_: IOException) {
      return null
    }
    val family = j3.git.Family(process, grouped, process.info().startInstant().orElse(null))
    try { process.outputStream.close() } catch (_: IOException) {}
    val until = System.nanoTime() + limitMs * 1_000_000
    try {
      while (System.nanoTime() < until && process.isAlive && !Files.exists(file)) {
        family.members()
        Thread.sleep(LOOK_MS)
      }
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    finally {
      family.members()
      j3.git.killAndWait(family)
      family.killGroup()
    }
    if (!Files.isRegularFile(file)) return null
    val read = Files.newInputStream(file).use { it.readNBytes(READ_LIMIT + 1) }
    if (read.size > READ_LIMIT) return null
    return read.toString(Charsets.UTF_8).takeIf { it.isNotBlank() && '\n' !in it && '\u0000' !in it }
  }
  catch (_: IOException) {
    return null
  }
  finally {
    try { folder.deleteRecursively() } catch (_: Exception) {}
  }
}

/**
 * The PATH agents are looked for and started with: the [login] shell's PATH first, then the entries of the [app]'s
 * own PATH that it does not have, then `~/.local/bin`, `~/.opencode/bin` (OpenCode's installer names it in a file that a
 * login shell does not read), `/opt/homebrew/bin` and `/usr/local/bin` when they exist and are not on it yet: the search for a program looks there also when it passes over an entry ([skippedPathEntry]).
 * Relative and empty entries are left out. Each folder once. On [windows] the entries are split and joined at `;`, a
 * whole one starts with a drive (`C:\`) or is a share (`\\server`), and `~\.local\bin` is added, with the folders of the makers'
 * installers under [local], its `%LOCALAPPDATA%` ([windowsInstallFolders]).
 */
fun agentPath(login: String?, app: String?, home: String, windows: Boolean = ON_WINDOWS, local: String? = null, exists: (String) -> Boolean): String {
  val separator = if (windows) ";" else ":"
  val whole: (String) -> Boolean = if (windows) { entry -> isWholeWindowsPath(entry) } else { entry -> entry.startsWith("/") }
  val out = LinkedHashSet<String>()
  for (path in listOf(login, app)) path?.split(separator)?.filter(whole)?.let(out::addAll)
  val extra = if (windows) listOf("${home.trimEnd('\\', '/')}\\.local\\bin") + local?.let { windowsInstallFolders(it) }.orEmpty() else listOf("${home.trimEnd('/')}/.local/bin", "${home.trimEnd('/')}/.opencode/bin", "/opt/homebrew/bin", "/usr/local/bin")
  for (folder in extra) if (folder !in out && exists(folder)) out += folder
  return out.joinToString(separator)
}

/** The start of a whole path on Windows: a drive and a slash, or a share with `\\` or `/`. */
private val WINDOWS_WHOLE = Regex("""^([A-Za-z]:[\\/]|[\\/][\\/][^\\/])""")

/** Whether [path] is a whole path on Windows: `C:\...`, or a share (`\\server\...`, or `//server/...` as the file picker writes it). */
fun isWholeWindowsPath(path: String): Boolean = WINDOWS_WHOLE.containsMatchIn(path)

/** [env] with the PATH of [agentPath]; everything else as it is. On [windows] a `Path` of other letters is that PATH. */
fun withAgentPath(env: Map<String, String>, login: String?, home: String, windows: Boolean = ON_WINDOWS, exists: (String) -> Boolean): Map<String, String> {
  val path = agentPath(login, pathOf(env, windows), home, windows, if (windows) env.entries.firstOrNull { it.key.equals("LOCALAPPDATA", ignoreCase = true) }?.value else null, exists)
  val rest = if (windows) env.filterKeys { !it.equals("PATH", ignoreCase = true) } else env
  return rest + ("PATH" to path)
}

/**
 * The login shell asked for its PATH: `SHELL` of [env] when it is a whole path, else zsh on a [mac] and sh elsewhere.
 * Null on [windows], which has no login shell: its PATH is read from the registry ([windowsPathNow]).
 */
fun loginShell(env: Map<String, String>, windows: Boolean, mac: Boolean): String? = when {
  windows -> null
  else -> env["SHELL"]?.takeIf { it.startsWith("/") } ?: if (mac) "/bin/zsh" else "/bin/sh"
}

/** An answer of the login shell ([ask]) that is kept: asked once ([start]), and again only by [askAgain]. */
internal class AskedPath(private val ask: () -> String?) {
  @Volatile private var answer = CompletableFuture<String?>()
  private val started = java.util.concurrent.atomic.AtomicBoolean()
  private val again = Mutex()

  val isDone: Boolean get() = answer.isDone

  /** Asks on a thread of its own, once. Later calls do nothing. */
  fun start() {
    if (!started.compareAndSet(false, true)) return
    val first = answer
    thread(isDaemon = true, name = "j3-login-path-start") { first.complete(try { ask() } catch (_: Exception) { null }) }
  }

  /** The answer, waited for [LOGIN_PATH_LIMIT_MS] and a little more at most; null when there is none. */
  fun get(): String? = try {
    answer.get(LOGIN_PATH_LIMIT_MS + 2_000, TimeUnit.MILLISECONDS)
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    null
  }
  catch (_: Exception) {
    null
  }

  /** Asks once more, and keeps the new answer; the old one when there is none now. One at a time. */
  suspend fun askAgain(): Unit = again.withLock {
    start()
    runInterruptible(Dispatchers.IO) {
      // The first answer is there before it is replaced: it never comes after the new one.
      get()
      try { ask() } catch (_: IOException) { null }?.let { answer = CompletableFuture.completedFuture(it) }
    }
  }
}

/**
 * The login shell's PATH, asked once per app start on a thread of its own ([start]); [env] waits for the answer,
 * [LOGIN_PATH_LIMIT_MS] at most, and goes on without it. Tests never ask the shell.
 */
object LoginPath {
  private val asked = AskedPath {
    // Tests and a j3 without its app never run the user's shell.
    val app = com.intellij.openapi.application.ApplicationManager.getApplication()
    if (app == null || app.isUnitTestMode) null
    else if (ON_WINDOWS) windowsPathNow()
    else {
      val mac = System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)
      loginShell(System.getenv(), ON_WINDOWS, mac)?.let { readLoginPath(it) }
    }
  }

  /** Asks the login shell, once. Later calls do nothing. */
  fun start(): Unit = asked.start()

  /** Asks the login shell once more, for a program that was not found: a new folder can be on its PATH since. The old answer stays when the shell gives none. */
  suspend fun askAgain(): Unit = asked.askAgain()

  /**
   * The login PATH, or null when there is none. Off the UI thread it waits for the answer, [LOGIN_PATH_LIMIT_MS] and
   * a little more at most; on the UI thread it never waits, and is null until the answer is there.
   */
  fun path(): String? {
    start()
    val ui = com.intellij.openapi.application.ApplicationManager.getApplication()?.isDispatchThread == true
    return if (ui && !asked.isDone) null else asked.get()
  }

  /** [base] with the agents' PATH ([withAgentPath]). */
  fun env(base: Map<String, String>): Map<String, String> =
    withAgentPath(base, path(), System.getProperty("user.home")) { Files.isDirectory(Path.of(it)) }
}

/** The environment of the app with the agents' PATH: for agents, sign-in terminals and project commands. */
fun agentEnv(): Map<String, String> = LoginPath.env(com.intellij.util.EnvironmentUtil.getEnvironmentMap())
