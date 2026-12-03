package j3.pulls

import com.intellij.openapi.diagnostic.Logger
import j3.agents.resolveCommand
import j3.git.GitUnavailable
import j3.git.runProcess
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException

/*
 * `gh` run for real (plan phase 11 section 4): the argv lists of `Gh.kt`, started through the tree's process runner
 * with an argv (never a shell), a time limit and an output limit, in the project's folder, with `ghEnvironment()`
 * over the login environment. `GH_TOKEN`, `GITHUB_TOKEN` and `GH_HOST` pass through from there untouched; j3 sets
 * and reads none of them.
 *
 * What `gh` prints on its error stream is never kept: it can name the account. A failure is a [GhProblem] from
 * `ghProblem`, whose words name no more than the exit code; a log line names the command and the kind of problem.
 * Nothing here runs on the UI thread: every call waits for `gh`.
 */

/** How long `gh` may take, and how much it may print: 30 s and 1 MiB; a creation 60 s; a diff 512 KiB, of which the start is kept. */
data class GhLimits(val seconds: Long = 30, val createSeconds: Long = 60, val outputBytes: Int = 1 shl 20, val diffBytes: Int = 512 shl 10)

/** What came of one run of `gh`: what it printed on its standard output, or why there is nothing. */
sealed interface GhResult {
  /** [cut]: [output] is the start of a longer output, which `gh` was stopped for. */
  data class Done(val output: String, val cut: Boolean = false) : GhResult

  data class Problem(val problem: GhProblem) : GhResult
}

/** Said when `gh` printed more than its limit. */
const val GH_TOO_MUCH: String = "gh printed more than j3 reads. Run it in a terminal to see why."

/** Said when a creation was stopped at its time limit: GitHub may have made the pull request all the same. */
const val GH_CREATE_UNSURE: String = "gh did not answer in time. The pull request may have been created: look on GitHub before you try again."

/** Said when a creation for the same branch, of other words or into another repository, is still running. */
const val GH_CREATE_BUSY: String = "A pull request for this branch is still being created."

/** Said when another comment on the same pull request is still being posted. */
const val GH_COMMENT_BUSY: String = "Another comment on this pull request is still being posted."

/** Said when what `gh` printed could not be read to its end. */
const val GH_UNREAD: String = "What gh printed could not be read to its end."

/**
 * The runs in progress that must not be started twice, by what they act on: a second ask while one runs waits for
 * it and gets its result. One map for the whole app, so two windows share it.
 */
private val RUNNING = ConcurrentHashMap<String, GhRunner.Running>()

/**
 * Runs `gh`. [loginEnv] is the login shell's environment (`gh` is looked for on its `PATH`); [log] gets one line per
 * failure, with the command's first two words and the kind of problem only.
 */
class GhRunner(
  private val loginEnv: () -> Map<String, String> = { j3.agents.agentEnv() },
  private val limits: GhLimits = GhLimits(),
  private val log: (String) -> Unit = { LOG.info(it) },
) {
  /** Whether `gh` is there and answers: `gh --version`. */
  fun found(dir: String): GhResult = run(dir, listOf("gh", "--version"))

  fun list(dir: String, slug: String, mine: Boolean): GhResult = run(dir, listArgs(slug, mine))

  fun ofBranch(dir: String, slug: String, branch: String): GhResult = run(dir, branchArgs(slug, branch))

  fun view(dir: String, slug: String, number: Int): GhResult = run(dir, viewArgs(slug, number))

  fun diff(dir: String, slug: String, number: Int): GhResult = run(dir, diffArgs(slug, number), maxBytes = limits.diffBytes, cutAtLimit = true)

  /**
   * Creates the pull request of [head] into [base] in [slug]; [body] goes on standard input. While a creation for
   * [head] from [dir] runs (into any repository), the same creation asked again waits for it and gets its result, and any other
   * is refused with [GH_CREATE_BUSY]: `gh` is started once. A creation stopped at its limit says the pull request
   * may be there ([GH_CREATE_UNSURE]).
   */
  fun create(dir: String, slug: String, head: String, base: String, title: String, draft: Boolean, body: String): GhResult {
    val args = createArgs(slug, head, base, title, draft)
    val what = (args + body).joinToString("\u0000")
    return once("create\u0000$dir\u0000$head", what, GH_CREATE_BUSY) {
      val result = run(dir, args, seconds = limits.createSeconds, stdin = body)
      if (result == GhResult.Problem(GhProblem.TimedOut)) GhResult.Problem(GhProblem.Other(GH_CREATE_UNSURE)) else result
    }
  }

  /** Posts [body] as a comment on pull request [number]; started once while one for the same pull request runs. */
  fun comment(dir: String, slug: String, number: Int, body: String): GhResult {
    val args = commentArgs(slug, number)
    return once("comment\u0000$slug\u0000$number", (args + body).joinToString("\u0000"), GH_COMMENT_BUSY) { run(dir, args, stdin = body) }
  }

  internal class Running(val what: String, val result: CompletableFuture<GhResult>)

  /** Runs [work] for [key] unless a run for [key] is going: the same [what] waits for that one, another is refused. */
  private fun once(key: String, what: String, busy: String, work: () -> GhResult): GhResult {
    val mine = CompletableFuture<GhResult>()
    val running = Running(what, mine)
    val earlier = RUNNING.putIfAbsent(key, running)
    if (earlier != null) {
      if (earlier.what != what) return GhResult.Problem(GhProblem.Other(busy))
      return try {
        earlier.result.get()
      }
      catch (_: ExecutionException) {
        GhResult.Problem(GhProblem.Other(GH_UNREAD))
      }
    }
    try {
      return work().also { mine.complete(it) }
    }
    catch (e: Throwable) {
      mine.completeExceptionally(e)
      throw e
    }
    finally {
      RUNNING.remove(key, running)
    }
  }

  /** Runs [args] (an argv of `Gh.kt`, starting with `gh`) in [dir]. Waits for `gh`: not for the UI thread. */
  internal fun run(dir: String, args: List<String>, seconds: Long = limits.seconds, maxBytes: Int = limits.outputBytes, stdin: String? = null, cutAtLimit: Boolean = false): GhResult {
    require(args.firstOrNull() == "gh") { "not a gh command" }
    val what = args.drop(1).take(2).joinToString(" ")
    val env = loginEnv()
    val gh = resolveCommand("gh", env["PATH"]) ?: return failed(what, GhProblem.NotInstalled)
    val command = listOf(gh) + args.drop(1)
    val ran = try {
      runProcess(dir, command, seconds, env + ghEnvironment(), maxBytes, stdin = stdin?.toByteArray(Charsets.UTF_8), cutAtLimit = cutAtLimit)
    }
    catch (_: GitUnavailable) {
      return failed(what, GhProblem.NotInstalled)
    }
    if (ran.cut) return GhResult.Done(ran.stdout.decodeToString(), cut = true)
    if (ran.exit == 0) return GhResult.Done(ran.stdout.decodeToString())
    // The runner's own words when it stopped gh: nothing of gh's in them, but they are matched, never shown.
    val head = command.take(2).joinToString(" ")
    val problem = when {
      ran.exit != null -> ghProblem(ran.exit, ran.errors, false) ?: GhProblem.Other(GH_UNREAD)
      ran.errors == "$head did not finish within $seconds seconds." -> GhProblem.TimedOut
      ran.errors == "$head printed more than ${maxBytes / 1024} KB." -> GhProblem.Other(GH_TOO_MUCH)
      else -> GhProblem.Other(GH_UNREAD)
    }
    return failed(what, problem)
  }

  private fun failed(what: String, problem: GhProblem): GhResult {
    val kind = when (problem) {
      is GhProblem.Other -> "other"
      else -> problem.toString()
    }
    log("gh $what failed: $kind")
    return GhResult.Problem(problem)
  }

  private companion object {
    val LOG = Logger.getInstance(GhRunner::class.java)
  }
}
