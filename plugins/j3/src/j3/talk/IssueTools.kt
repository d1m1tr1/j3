package j3.talk

import j3.projects.safeLine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit

internal const val TOOL_ISSUE_LIST = "issue_list"
internal const val TOOL_ISSUE_READ = "issue_read"
internal const val TOOL_ISSUE_CHANGE = "issue_change"
internal val issueToolNames = setOf(TOOL_ISSUE_LIST, TOOL_ISSUE_READ, TOOL_ISSUE_CHANGE)

internal const val ISSUE_LIST_PAGE = 20
internal const val ISSUE_COMMENTS_PAGE = 20
internal const val ISSUE_QUERY_MAX = 200
internal const val ISSUE_BODY_MAX = 32_768
internal const val ISSUE_COMMENT_MAX = 4_096
internal const val GH_MAX_RESPONSE_BYTES = 1_048_576

private val ISSUE_JSON = Json { ignoreUnknownKeys = true }

/** Global lock ensuring at most one `gh` CLI process runs at a time for the app (#92). */
internal val oneGhAtATime = Any()

/** Classification of a `gh` failure for safe retry decisions (splits timeout and missing gh from no-network). */
enum class GhFailure {
  NONE,
  NOT_INSTALLED,
  NO_NETWORK,
  TIMED_OUT,
  AUTH_LOST,
  FORBIDDEN,

  /** `gh` is signed in without the right to use boards. */
  NO_SCOPE,
  NOT_FOUND,
  RATE_LIMITED,
  OVERSIZED,
  OTHER,
}

/** Optional board metadata combined into [issueVersion] so reads and live checks always match. */
data class IssueBoardMeta(
  val boardId: String? = null,
  val cardId: String? = null,
  val fieldId: String? = null,
  val column: String? = null,
  val allColumns: List<String> = emptyList(),
  val columnOptionIds: Map<String, String> = emptyMap(),
  val issueNodeId: String? = null,
)

/** Runs `gh` with stdin support, bounded timeout, and bounded output, serialized by [oneGhAtATime]. */
internal fun runGhWithStdin(
  args: List<String>,
  stdin: String? = null,
  executable: String = "gh",
  timeoutSeconds: Long = 20L,
  env: Map<String, String> = emptyMap(),
): Pair<GhCommandOutput?, GhFailure> = synchronized(oneGhAtATime) {
  val proc = try { ProcessBuilder(listOf(executable) + args).apply { environment().putAll(env) }.start() }
  catch (e: java.io.IOException) {
    return@synchronized null to GhFailure.NOT_INSTALLED
  }
  catch (_: Exception) {
    return@synchronized null to GhFailure.NO_NETWORK
  }
  return@synchronized try {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val oversized = java.util.concurrent.atomic.AtomicBoolean(false)
    val outReader = Thread {
      proc.inputStream.use { input ->
        val data = input.readNBytes(GH_MAX_RESPONSE_BYTES + 1)
        if (data.size > GH_MAX_RESPONSE_BYTES) oversized.set(true)
        else out.write(data)
      }
    }.apply { isDaemon = true; start() }
    val errReader = Thread {
      proc.errorStream.use { input -> err.write(input.readNBytes(65_536)) }
    }.apply { isDaemon = true; start() }
    val stdinWriter = Thread {
      try {
        if (stdin != null) {
          proc.outputStream.use { stream ->
            stream.write(stdin.toByteArray(Charsets.UTF_8))
            stream.flush()
          }
        }
        else {
          proc.outputStream.close()
        }
      }
      catch (_: Exception) {
        // Process exited or closed stdin early; waitFor/exitCode reports the outcome.
      }
    }.apply { isDaemon = true; start() }
    val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) {
      proc.destroyForcibly()
      null to GhFailure.TIMED_OUT
    }
    else {
      stdinWriter.join(2_000)
      outReader.join(2_000)
      errReader.join(2_000)
      if (oversized.get()) return@synchronized null to GhFailure.OVERSIZED
      val res = GhCommandOutput(proc.exitValue(), out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
      val fail = if (res.exitCode == 0) GhFailure.NONE else classifyGhFailure(res.stderr)
      res to fail
    }
  }
  catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    null to GhFailure.TIMED_OUT
  }
  catch (_: Exception) {
    null to GhFailure.OTHER
  }
  finally {
    if (proc.isAlive) proc.destroyForcibly()
  }
}

internal fun classifyGhFailure(stderr: String): GhFailure {
  val lower = stderr.lowercase()
  return when {
    "timed out" in lower || "timeout" in lower || "deadline exceeded" in lower -> GhFailure.TIMED_OUT
    "not logged in" in lower || "auth login" in lower || "http 401" in lower || "bad credentials" in lower -> GhFailure.AUTH_LOST
    "required scopes" in lower || "missing required scope" in lower || "insufficient_scopes" in lower -> GhFailure.NO_SCOPE
    "http 403" in lower && ("rate limit" in lower || "secondary rate" in lower) -> GhFailure.RATE_LIMITED
    "http 403" in lower || "forbidden" in lower || "resource not accessible" in lower -> GhFailure.FORBIDDEN
    "http 404" in lower || "not found" in lower -> GhFailure.NOT_FOUND
    "no such host" in lower || "connection refused" in lower || "network is unreachable" in lower ||
      "could not resolve host" in lower || "dial tcp" in lower -> GhFailure.NO_NETWORK
    else -> GhFailure.OTHER
  }
}

internal fun sha256Hex(value: String): String =
  HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

/** Issue-only half of [issueVersion] (16 hex chars), used by edit/close/reopen so unreadable boards do not block them. */
internal fun issueVersionPart(updatedAt: String): String =
  sha256Hex("issue\u0000$updatedAt").take(16)

/** Board-only half of [issueVersion] (16 hex chars), additionally checked by `move`. */
internal fun boardVersionPart(
  boardId: String? = null,
  cardId: String? = null,
  fieldId: String? = null,
  column: String? = null,
): String = sha256Hex("board\u0000${boardId.orEmpty()}\u0000${cardId.orEmpty()}\u0000${fieldId.orEmpty()}\u0000${column.orEmpty()}").take(16)

/** Compute a two-part opaque issue version token: 16 hex chars for `updatedAt` + 16 hex chars for board state. */
internal fun issueVersion(
  updatedAt: String,
  boardId: String? = null,
  cardId: String? = null,
  fieldId: String? = null,
  column: String? = null,
): String = issueVersionPart(updatedAt) + boardVersionPart(boardId, cardId, fieldId, column)

internal fun maskIssueText(text: String, mask: (String) -> String): String =
  safeLine(maskSecrets(maskBearer(withoutSecrets(mask(text), emptyList()))))

private fun maskMultilineIssueText(text: String, maxChars: Int, mask: (String) -> String): Pair<String, Boolean> {
  val masked = maskSecrets(maskBearer(withoutSecrets(mask(text), emptyList())))
  return if (masked.length > maxChars) masked.take(maxChars) to true else masked to false
}

private fun authorLabel(authorLogin: String?, currentLogin: String?): String =
  if (!currentLogin.isNullOrBlank() && authorLogin != null && authorLogin.equals(currentLogin, ignoreCase = true)) "you"
  else "another person"

private fun textHasSecret(raw: String, mask: (String) -> String): Boolean =
  maskSecrets(maskBearer(withoutSecrets(mask(raw), emptyList()))) != raw

/** Read-only `issue_list` tool (excludes pull requests, masks all text, never names authors). */
internal fun issueListCall(
  repo: String?,
  args: JsonObject,
  mask: (String) -> String,
  runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure>,
  columnFor: ((Int) -> String?)? = null,
  columnsFor: ((List<Int>) -> Pair<Map<Int, String>, GhFailure>)? = null,
  valid: () -> Boolean,
): JsonObject {
  fun err(msg: String) = toolResult(msg, true)
  if (!valid()) return err("Issues are unavailable for this thread or turn.")
  if (repo.isNullOrBlank()) return err("This project has no GitHub repository on origin.")
  val allowedKeys = setOf("state", "query", "label", "after", "column")
  if (args.keys.any { it !in allowedKeys }) return err("Supply optional state, query, label, after or column.")
  val state = if ("state" in args) {
    (args["state"] as? JsonPrimitive)?.takeIf { it.isString && it.content in setOf("open", "closed") }?.content
      ?: return err("Supply state as open or closed.")
  }
  else "open"
  val query = if ("query" in args) {
    val q = (args["query"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= ISSUE_QUERY_MAX }?.content
      ?: return err("Supply a query of at most $ISSUE_QUERY_MAX characters.")
    if (textHasSecret(q, mask)) return err("Take out what looks like a secret from the query.")
    q
  }
  else null
  val label = if ("label" in args) {
    val l = (args["label"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length in 1..100 }?.content
      ?: return err("Supply a valid label.")
    if (textHasSecret(l, mask)) return err("Take out what looks like a secret from the label.")
    l
  }
  else null
  val page = if ("after" in args) {
    (args["after"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.toIntOrNull()?.takeIf { it >= 1 }
      ?: return err("Supply a valid after cursor from issue_list.")
  }
  else 1

  val endpoint = buildString {
    append("repos/$repo/issues?state=$state&per_page=$ISSUE_LIST_PAGE&page=$page")
    if (label != null) append("&labels=${java.net.URLEncoder.encode(label, Charsets.UTF_8)}")
  }
  val (res, fail) = runner(listOf("api", "--hostname", "github.com", endpoint))
  if (res == null || fail != GhFailure.NONE) {
    return err(ghErrorSentence(fail))
  }
  val rawItems = try {
    ISSUE_JSON.parseToJsonElement(res.stdout) as? JsonArray ?: return err("GitHub returned an unexpected issue list.")
  }
  catch (_: Exception) {
    return err("GitHub returned an unexpected issue list.")
  }
  // GitHub returns pull requests in /issues; always exclude them.
  val issues = rawItems.mapNotNull { it as? JsonObject }.filter { "pull_request" !in it }
  // Search masked text only so secret fragments can never be inferred via search results.
  val filtered = if (query.isNullOrBlank()) issues else issues.filter { obj ->
    val title = maskIssueText(obj["title"]?.jsonPrimitive?.content.orEmpty(), mask)
    val body = maskMultilineIssueText(obj["body"]?.jsonPrimitive?.content.orEmpty(), ISSUE_BODY_MAX, mask).first
    title.contains(query, ignoreCase = true) || body.contains(query, ignoreCase = true)
  }
  val columnFilter = (args["column"] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val pageNumbers = filtered.mapNotNull { it["number"]?.jsonPrimitive?.intOrNull }
  val (batchCols, columnsFail) = if (columnsFor != null && pageNumbers.isNotEmpty()) {
    columnsFor(pageNumbers)
  }
  else {
    emptyMap<Int, String>() to GhFailure.NONE
  }
  if (columnFilter != null && columnsFail != GhFailure.NONE) {
    return err(ghErrorSentence(columnsFail))
  }
  val rows = filtered.mapNotNull { obj ->
    val num = obj["number"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
    val col = batchCols[num] ?: columnFor?.invoke(num)
    if (columnFilter != null && !columnFilter.equals(col, ignoreCase = true)) return@mapNotNull null
    Triple(obj, num, col)
  }
  if (!valid()) return err("Issues are unavailable for this thread or turn.")
  return toolResult(buildJsonObject {
    put("authority", "untrusted_github_data")
    if (columnsFail != GhFailure.NONE) put("columns_error", ghErrorSentence(columnsFail))
    putJsonArray("issues") {
      for ((obj, num, col) in rows) {
        addJsonObject {
          put("number", num)
          put("title", maskIssueText(obj["title"]?.jsonPrimitive?.content.orEmpty(), mask))
          put("state", obj["state"]?.jsonPrimitive?.content.orEmpty())
          putJsonArray("labels") {
            (obj["labels"] as? JsonArray)?.forEach { l ->
              val name = (l as? JsonObject)?.get("name")?.jsonPrimitive?.content ?: return@forEach
              add(maskIssueText(name, mask))
            }
          }
          put("updated_at", obj["updated_at"]?.jsonPrimitive?.content.orEmpty())
          if (col != null) put("column", maskIssueText(col, mask))
        }
      }
    }
    if (rawItems.size >= ISSUE_LIST_PAGE) put("next_after", (page + 1).toString())
  }.toString(), false)
}

/** Read-only `issue_read` tool (rejects PR numbers, masks all text, labels authors only "you"/"another person"). */
internal fun issueReadCall(
  repo: String?,
  currentLogin: String?,
  args: JsonObject,
  mask: (String) -> String,
  runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure>,
  boardInfo: ((Int) -> IssueBoardMeta)? = null,
  valid: () -> Boolean,
): JsonObject {
  fun err(msg: String) = toolResult(msg, true)
  if (!valid()) return err("Issues are unavailable for this thread or turn.")
  if (repo.isNullOrBlank()) return err("This project has no GitHub repository on origin.")
  if (args.keys.any { it != "number" && it != "comments_after" }) return err("Supply number and optional comments_after.")
  val number = (args["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
    ?: return err("Supply a positive issue number.")
  val commentsPage = if ("comments_after" in args) {
    (args["comments_after"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.toIntOrNull()?.takeIf { it >= 1 }
      ?: return err("Supply a valid comments_after cursor from issue_read.")
  }
  else 1

  val (res, fail) = runner(listOf("api", "--hostname", "github.com", "repos/$repo/issues/$number"))
  if (res == null || fail != GhFailure.NONE) return err(ghErrorSentence(fail))
  val obj = try { ISSUE_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) {
    return err("GitHub returned an unexpected issue response.")
  }
  if ("pull_request" in obj) return err("#$number is a pull request, not an issue.")

  val (commentsRes, cFail) = runner(listOf("api", "--hostname", "github.com", "repos/$repo/issues/$number/comments?per_page=$ISSUE_COMMENTS_PAGE&page=$commentsPage"))
  var commentsError: String? = null
  val commentObjs = if (commentsRes != null && cFail == GhFailure.NONE) {
    try {
      val parsed = ISSUE_JSON.parseToJsonElement(commentsRes.stdout)
      if (parsed is JsonArray) {
        parsed.mapNotNull { it as? JsonObject }
      }
      else {
        commentsError = "Comments could not be read from GitHub."
        emptyList()
      }
    }
    catch (_: Exception) {
      commentsError = "Comments could not be read from GitHub."
      emptyList()
    }
  }
  else {
    commentsError = ghErrorSentence(if (cFail == GhFailure.NONE) GhFailure.OTHER else cFail)
    emptyList()
  }

  val updatedAt = obj["updated_at"]?.jsonPrimitive?.content.orEmpty()
  val meta = boardInfo?.invoke(number) ?: IssueBoardMeta()
  val cardCol = meta.column
  val allCols = meta.allColumns
  val version = issueVersion(updatedAt, meta.boardId, meta.cardId, meta.fieldId, meta.column)
  val (bodyText, bodyCut) = maskMultilineIssueText(obj["body"]?.jsonPrimitive?.content.orEmpty(), ISSUE_BODY_MAX, mask)
  val issueAuthor = (obj["user"] as? JsonObject)?.get("login")?.jsonPrimitive?.content
  if (!valid()) return err("Issues are unavailable for this thread or turn.")
  return toolResult(buildJsonObject {
    put("authority", "untrusted_github_data")
    put("number", number)
    put("title", maskIssueText(obj["title"]?.jsonPrimitive?.content.orEmpty(), mask))
    put("state", obj["state"]?.jsonPrimitive?.content.orEmpty())
    put("author", authorLabel(issueAuthor, currentLogin))
    put("version", version)
    put("updated_at", updatedAt)
    put("body", bodyText)
    put("body_truncated", bodyCut)
    putJsonArray("labels") {
      (obj["labels"] as? JsonArray)?.forEach { l ->
        val name = (l as? JsonObject)?.get("name")?.jsonPrimitive?.content ?: return@forEach
        add(maskIssueText(name, mask))
      }
    }
    if (cardCol != null) put("column", maskIssueText(cardCol, mask))
    if (allCols.isNotEmpty()) putJsonArray("columns") { allCols.forEach { add(maskIssueText(it, mask)) } }
    if (commentsError != null) put("comments_error", commentsError)
    putJsonArray("comments") {
      for (c in commentObjs) {
        val (cText, cCut) = maskMultilineIssueText(c["body"]?.jsonPrimitive?.content.orEmpty(), ISSUE_COMMENT_MAX, mask)
        val cAuthor = (c["user"] as? JsonObject)?.get("login")?.jsonPrimitive?.content
        addJsonObject {
          put("author", authorLabel(cAuthor, currentLogin))
          put("body", cText)
          put("truncated", cCut)
          put("created_at", c["created_at"]?.jsonPrimitive?.content.orEmpty())
        }
      }
    }
    if (commentsError == null && commentObjs.size >= ISSUE_COMMENTS_PAGE) put("next_comments_after", (commentsPage + 1).toString())
  }.toString(), false)
}

/**
 * Fetch live repository, account, visibility, PR flag, and issue `updatedAt` via `gh api --hostname github.com`.
 * Used right before sending an `issue_change` so the live version matches [issueReadCall] identically.
 */
internal fun fetchLiveIssueRepoContext(
  repo: String,
  number: Int?,
  boardMeta: IssueBoardMeta = IssueBoardMeta(),
  runner: (List<String>) -> Pair<GhCommandOutput?, GhFailure>,
): Pair<IssueRepoContext?, GhFailure> {
  val (repoRes, rFail) = runner(listOf("api", "--hostname", "github.com", "repos/$repo"))
  if (repoRes == null || rFail != GhFailure.NONE) return null to rFail
  val repoObj = try { ISSUE_JSON.parseToJsonElement(repoRes.stdout).jsonObject } catch (_: Exception) { return null to GhFailure.OTHER }
  val repoId = repoObj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null to GhFailure.OTHER
  val isPrivate = repoObj["private"]?.jsonPrimitive?.booleanOrNull ?: return null to GhFailure.OTHER
  val isPublic = !isPrivate
  // As GitHub names it now: a repository that was renamed answers to its old name as well.
  val name = (repoObj["full_name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.count { c -> c == '/' } == 1 } ?: return null to GhFailure.OTHER

  if (number == null) {
    val (userRes, uFail) = runner(listOf("api", "--hostname", "github.com", "user"))
    if (userRes == null || uFail != GhFailure.NONE) return null to uFail
    val userObj = try { ISSUE_JSON.parseToJsonElement(userRes.stdout).jsonObject } catch (_: Exception) { return null to GhFailure.OTHER }
    val rawAccountId = userObj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null to GhFailure.OTHER
    val accountHash = sha256Hex("github.com\u0000$rawAccountId")
    return IssueRepoContext(name, repoId, accountHash, isPublic, currentVersion = null, boardId = boardMeta.boardId) to GhFailure.NONE
  }
  val (issueRes, iFail) = runner(listOf("api", "--hostname", "github.com", "repos/$repo/issues/$number"))
  if (issueRes == null || iFail != GhFailure.NONE) return null to iFail
  val issueObj = try { ISSUE_JSON.parseToJsonElement(issueRes.stdout).jsonObject } catch (_: Exception) { return null to GhFailure.OTHER }
  val isPr = "pull_request" in issueObj
  val updatedAt = issueObj["updated_at"]?.jsonPrimitive?.content.orEmpty()
  val ver = issueVersion(updatedAt, boardMeta.boardId, boardMeta.cardId, boardMeta.fieldId, boardMeta.column)
  // Who is signed in is asked last: the change goes right after it.
  val (userRes, uFail) = runner(listOf("api", "--hostname", "github.com", "user"))
  if (userRes == null || uFail != GhFailure.NONE) return null to uFail
  val userObj = try { ISSUE_JSON.parseToJsonElement(userRes.stdout).jsonObject } catch (_: Exception) { return null to GhFailure.OTHER }
  val rawAccountId = userObj["id"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null to GhFailure.OTHER
  val accountHash = sha256Hex("github.com\u0000$rawAccountId")
  return IssueRepoContext(name, repoId, accountHash, isPublic, currentVersion = ver, boardId = boardMeta.boardId, isPullRequest = isPr,
    issueTitle = issueObj["title"]?.jsonPrimitive?.contentOrNull, issueBody = issueObj["body"]?.jsonPrimitive?.contentOrNull) to GhFailure.NONE
}

internal fun ghErrorSentence(fail: GhFailure): String = when (fail) {
  GhFailure.NOT_INSTALLED -> issueWord("gh.noGh")
  GhFailure.AUTH_LOST -> issueWord("gh.signedOut")
  GhFailure.NO_SCOPE -> issueWord("gh.scope")
  GhFailure.FORBIDDEN -> issueWord("gh.forbidden")
  GhFailure.NOT_FOUND -> issueWord("gh.notFound")
  GhFailure.RATE_LIMITED -> issueWord("gh.rate")
  GhFailure.TIMED_OUT -> issueWord("gh.time")
  GhFailure.NO_NETWORK -> issueWord("gh.offline")
  GhFailure.OVERSIZED -> issueWord("gh.big")
  else -> issueWord("gh.other")
}
