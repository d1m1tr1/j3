package j3.talk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

private const val GH_TIMEOUT_SECONDS = 20L
private const val GH_MAX_BYTES = 1_048_576
/** How many jobs or checks GitHub gives at a time, and how often it is asked for more. */
private const val PAGE = 100
private const val PAGES_MAX = 10

/** What one page holds of the list [key] in [json], and how many there are on all pages; null for what cannot be read. */
private fun pageOf(json: String, key: String): Pair<List<JsonObject>, Int?>? = try {
  GH_JSON.parseToJsonElement(json).jsonObject.let { page -> (page[key] as? JsonArray)?.map { it.jsonObject }.orEmpty() to page["total_count"]?.jsonPrimitive?.intOrNull }
}
catch (_: Exception) { null }

/** All that [read] gives, page after page, and whether that is all there is. Null when a page could not be read. */
private fun allPages(read: (page: Int) -> Pair<List<JsonObject>, Int?>?): Pair<List<JsonObject>, Boolean>? {
  val all = ArrayList<JsonObject>()
  for (page in 1..PAGES_MAX) {
    val (some, total) = read(page) ?: return null
    all += some
    if (some.size < PAGE || (total != null && all.size >= total)) return all to true
  }
  return all to false
}

/** What `gh` and `git` say when there is no network. It is no answer of GitHub's. */
private val NO_NETWORK = listOf("could not resolve host", "no such host", "error connecting", "dial tcp")

/** How a job or a check ended that did not fail. JSON's null is no word here. */
private val ENDED_WELL = setOf("success", "skipped", "neutral", "null", null)
private val GH_JSON = Json { ignoreUnknownKeys = true }

/** Result of invoking the `gh` CLI (seam for fake `gh` processes in tests). */
internal data class GhCommandOutput(val exitCode: Int, val stdout: String, val stderr: String)

/** Runs `gh` with a bounded timeout and stdout/stderr cap. Destroys unfinished processes on interrupt. Never logs credentials. */
internal fun runGhProcess(args: List<String>, executable: String = "gh", timeoutSeconds: Long = GH_TIMEOUT_SECONDS, env: Map<String, String> = emptyMap()): GhCommandOutput? {
  val proc = try { ProcessBuilder(listOf(executable) + args).apply { environment().putAll(env) }.redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start() } catch (_: Exception) { return null }
  return try {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val outReader = Thread { proc.inputStream.use { input -> out.write(input.readNBytes(GH_MAX_BYTES)) } }.apply { isDaemon = true; start() }
    val errReader = Thread { proc.errorStream.use { input -> err.write(input.readNBytes(GH_MAX_BYTES)) } }.apply { isDaemon = true; start() }
    val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) {
      proc.destroyForcibly()
      null
    }
    else {
      outReader.join(2_000)
      errReader.join(2_000)
      GhCommandOutput(proc.exitValue(), out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
    }
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    null
  }
  catch (_: Exception) {
    null
  }
  finally {
    if (proc.isAlive) proc.destroyForcibly()
  }
}

/**
 * Real `gh` probe for `wait_for` / `WaitPoller`.
 * Supports `run`, `checks`, and `release` against `github.com`.
 * Maps network loss, sign-in loss, missing target, rerun, new commit, and failed job/check names cleanly.
 */
internal fun ghWaitProbe(
  repo: String,
  kind: WaitKind,
  targetId: String,
  boundTo: String?,
  runner: (List<String>) -> GhCommandOutput? = { runGhProcess(it) },
): WaitProbe {
  fun classifyError(stderr: String): WaitProbe {
    val lower = stderr.lowercase()
    return when {
      NO_NETWORK.any { it in lower } -> WaitProbe.NetworkError
      "not logged in" in lower || "auth login" in lower || "http 401" in lower || "bad credentials" in lower ->
        WaitProbe.AuthLost("gh is not signed in.")
      "http 404" in lower || "not found" in lower || "could not resolve" in lower ->
        WaitProbe.Deleted("The target could not be found on GitHub.")
      else -> WaitProbe.NetworkError
    }
  }

  return when (kind) {
    WaitKind.RUN -> {
      val res = runner(listOf("api", "repos/$repo/actions/runs/$targetId")) ?: return WaitProbe.NetworkError
      if (res.exitCode != 0) return classifyError(res.stderr)
      val json = try { GH_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) { return WaitProbe.NetworkError }
      val attempt = json["run_attempt"]?.jsonPrimitive?.intOrNull?.toString() ?: "1"
      val url = json["html_url"]?.jsonPrimitive?.content
      // `.github/workflows/release.yml`: the file is what the user knows it by.
      val name = json["path"]?.jsonPrimitive?.content?.substringBefore('@')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
      val status = json["status"]?.jsonPrimitive?.content?.lowercase()
      val conclusion = json["conclusion"]?.jsonPrimitive?.content?.lowercase()
      if (boundTo != null && boundTo != attempt) return WaitProbe.Changed(WaitOutcome.RERUN, url)
      if (status != "completed") return WaitProbe.StillRunning(attempt, url, name)
      when (conclusion) {
        "success" -> WaitProbe.Completed(WaitOutcome.PASSED, url, name = name)
        "cancelled" -> WaitProbe.Completed(WaitOutcome.CANCELLED, url, name = name)
        else -> {
          val read = allPages { page ->
            runner(listOf("api", "repos/$repo/actions/runs/$targetId/jobs?per_page=$PAGE&page=$page"))?.takeIf { it.exitCode == 0 }?.let { pageOf(it.stdout, "jobs") }
          }
          val failed = read?.first?.filter { it["conclusion"]?.jsonPrimitive?.content?.lowercase() !in ENDED_WELL }
          // Without the last page nobody knows how many there are.
          val jobs = read?.takeIf { it.second }?.first
          WaitProbe.Completed(WaitOutcome.FAILED, url, failed.orEmpty().mapNotNull { it["name"]?.jsonPrimitive?.content }.take(MAX_FAILED_NAMES), failed?.size?.takeIf { jobs != null }, jobs?.size, name)
        }
      }
    }
    WaitKind.CHECKS -> {
      val prRes = runner(listOf("api", "repos/$repo/pulls/$targetId")) ?: return WaitProbe.NetworkError
      if (prRes.exitCode != 0) return classifyError(prRes.stderr)
      val pr = try { GH_JSON.parseToJsonElement(prRes.stdout).jsonObject } catch (_: Exception) { return WaitProbe.NetworkError }
      val sha = (pr["head"] as? JsonObject)?.get("sha")?.jsonPrimitive?.content ?: return WaitProbe.NetworkError
      val url = pr["html_url"]?.jsonPrimitive?.content
      if (boundTo != null && boundTo != sha) return WaitProbe.Changed(WaitOutcome.NEW_COMMIT, url)
      var problem: WaitProbe = WaitProbe.NetworkError
      val (allRuns, complete) = allPages { page ->
        val res = runner(listOf("api", "repos/$repo/commits/$sha/check-runs?per_page=$PAGE&page=$page"))
        if (res != null && res.exitCode != 0) problem = classifyError(res.stderr)
        res?.takeIf { it.exitCode == 0 }?.let { pageOf(it.stdout, "check_runs") }
      } ?: return problem
      // Of checks that were not read nobody knows whether they passed.
      if (!complete) return WaitProbe.StillRunning(sha, url)
      if (allRuns.isEmpty() || allRuns.any { it["status"]?.jsonPrimitive?.content?.lowercase() != "completed" }) {
        return WaitProbe.StillRunning(sha, url)
      }
      val failed = allRuns.filter {
        it["conclusion"]?.jsonPrimitive?.content?.lowercase() !in ENDED_WELL
      }
      if (failed.isEmpty()) WaitProbe.Completed(WaitOutcome.PASSED, url)
      else WaitProbe.Completed(WaitOutcome.FAILED, url, failed.mapNotNull { it["name"]?.jsonPrimitive?.content }.take(MAX_FAILED_NAMES), failed.size, allRuns.size)
    }
    WaitKind.RELEASE -> {
      val res = runner(listOf("api", "repos/$repo/releases/tags/$targetId")) ?: return WaitProbe.NetworkError
      if (res.exitCode != 0) {
        val lower = res.stderr.lowercase()
        // A release tag that does not exist yet is what we are waiting for.
        if ("http 404" in lower || "not found" in lower) {
          // GitHub says the same of a repository that is gone or may not be read: that one is not waited for.
          val there = runner(listOf("api", "repos/$repo")) ?: return WaitProbe.NetworkError
          return if (there.exitCode == 0) WaitProbe.StillRunning(targetId, null) else classifyError(there.stderr)
        }
        return classifyError(res.stderr)
      }
      val json = try { GH_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) { return WaitProbe.NetworkError }
      val draft = json["draft"]?.jsonPrimitive?.booleanOrNull == true
      val url = json["html_url"]?.jsonPrimitive?.content
      if (draft) WaitProbe.StillRunning(targetId, url) else WaitProbe.Completed(WaitOutcome.PASSED, url)
    }
  }
}
