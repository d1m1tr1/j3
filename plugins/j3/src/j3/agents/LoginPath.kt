package j3.agents

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/*
 * The PATH of the user's login shell. An app started from the Dock gets launchd's short PATH, and the agents the
 * user installed (`~/.local/bin/claude`, `agy`, `npx` of Homebrew) are not on it. j3 asks the login shell once at
 * start for its PATH, and for nothing else: the shell prints PATH between two marks, and only that is read.
 */

/** How long the login shell may take to print its PATH. */
const val LOGIN_PATH_LIMIT_MS: Long = 5_000

private const val MARK = "_J3_PATH_"

/** How much of what the shell prints is read: a profile may print a greeting first. */
private const val READ_LIMIT = 256 * 1024

/**
 * The PATH of the login shell [shell]: `<shell> -l -c` with a command that prints PATH between two marks. The shell
 * is sent nothing, what it writes to its error stream is dropped, and it and what it started are stopped after
 * [limitMs]. Null when it is not there, did not answer in time, or printed no marked PATH.
 */
fun readLoginPath(shell: String, limitMs: Long = LOGIN_PATH_LIMIT_MS): String? {
  if (!shell.startsWith("/") || !Files.isExecutable(Path.of(shell))) return null
  val (launch, grouped) = j3.git.inOwnGroup(listOf(shell, "-l", "-c", "printf '%s%s%s' '$MARK' \"\$PATH\" '$MARK'"))
  val home = Path.of(System.getProperty("user.home"))
  val builder = ProcessBuilder(launch).directory(home.toFile().takeIf { it.isDirectory }).redirectError(ProcessBuilder.Redirect.DISCARD)
  val process = try {
    builder.start()
  }
  catch (_: IOException) {
    return null
  }
  val family = j3.git.Family(process, grouped, process.info().startInstant().orElse(null))
  try { process.outputStream.close() } catch (_: IOException) {}
  val read = AtomicReference<ByteArray?>(null)
  val reader = thread(isDaemon = true, name = "j3-login-path") {
    try {
      read.set(process.inputStream.readNBytes(READ_LIMIT))
    }
    catch (_: IOException) {
    }
  }
  try {
    reader.join(limitMs)
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
  }
  finally {
    family.members()
    j3.git.killAndWait(family)
    family.killGroup()
  }
  val text = read.get()?.toString(Charsets.UTF_8) ?: return null
  val end = text.lastIndexOf(MARK).takeIf { it >= 0 } ?: return null
  val start = text.lastIndexOf(MARK, end - 1).takeIf { it >= 0 } ?: return null
  return text.substring(start + MARK.length, end).takeIf { it.isNotBlank() && '\n' !in it && '\u0000' !in it }
}

/**
 * The PATH agents are looked for and started with: the [login] shell's PATH first, then the entries of the [app]'s
 * own PATH that it does not have, then `~/.local/bin` and `/opt/homebrew/bin` when they exist and are not on it yet.
 * Relative and empty entries are left out. Each folder once.
 */
fun agentPath(login: String?, app: String?, home: String, exists: (String) -> Boolean): String {
  val out = LinkedHashSet<String>()
  for (path in listOf(login, app)) path?.split(File.pathSeparator)?.filter { it.startsWith("/") }?.let(out::addAll)
  for (folder in listOf("${home.trimEnd('/')}/.local/bin", "/opt/homebrew/bin")) if (folder !in out && exists(folder)) out += folder
  return out.joinToString(File.pathSeparator)
}

/** [env] with the PATH of [agentPath]; everything else as it is. */
fun withAgentPath(env: Map<String, String>, login: String?, home: String, exists: (String) -> Boolean): Map<String, String> =
  env + ("PATH" to agentPath(login, env["PATH"], home, exists))

/**
 * The login shell's PATH, asked once per app start on a thread of its own ([start]); [env] waits for the answer,
 * [LOGIN_PATH_LIMIT_MS] at most, and goes on without it. Tests never ask the shell.
 */
object LoginPath {
  private val answer = CompletableFuture<String?>()
  private val started = java.util.concurrent.atomic.AtomicBoolean()

  /** Asks the login shell, once. Later calls do nothing. */
  fun start() {
    if (!started.compareAndSet(false, true)) return
    // Tests and a j3 without its app never run the user's shell.
    val app = com.intellij.openapi.application.ApplicationManager.getApplication()
    if (app == null || app.isUnitTestMode) {
      answer.complete(null)
      return
    }
    thread(isDaemon = true, name = "j3-login-path-start") {
      val shell = System.getenv("SHELL")?.takeIf { it.startsWith("/") } ?: "/bin/zsh"
      answer.complete(try { readLoginPath(shell) } catch (_: Exception) { null })
    }
  }

  /** The login PATH, or null when there is none (yet, after the limit). */
  fun path(): String? {
    start()
    return try { answer.get(LOGIN_PATH_LIMIT_MS + 1_000, TimeUnit.MILLISECONDS) } catch (_: Exception) { null }
  }

  /** [base] with the agents' PATH ([withAgentPath]). */
  fun env(base: Map<String, String>): Map<String, String> =
    withAgentPath(base, path(), System.getProperty("user.home")) { Files.isDirectory(Path.of(it)) }
}

/** The environment of the app with the agents' PATH: for agents, sign-in terminals and project commands. */
fun agentEnv(): Map<String, String> = LoginPath.env(com.intellij.util.EnvironmentUtil.getEnvironmentMap())
