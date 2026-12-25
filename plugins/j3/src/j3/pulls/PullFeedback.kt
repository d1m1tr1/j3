package j3.pulls

import j3.git.isBranchName
import j3.git.withoutSecrets as cleanGitUrl
import j3.projects.safeLine
import j3.projects.safePath
import j3.talk.maskBearer
import j3.talk.validCodePath
import j3.talk.withoutSecrets
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

private const val MAX_COMMENTS = 16
private const val MAX_CHECKS = 30
private val oid = Regex("[0-9a-f]{40}")
private val invisible = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

internal val feedbackQuery = """
  query Feedback(${'$'}owner: String!, ${'$'}name: String!, ${'$'}number: Int!) {
    repository(owner: ${'$'}owner, name: ${'$'}name) {
      nameWithOwner
      pullRequest(number: ${'$'}number) {
        number headRefName headRefOid
        reviews(last: 8, states: [APPROVED, CHANGES_REQUESTED, COMMENTED]) {
          pageInfo { hasPreviousPage }
          nodes { state bodyText commit { oid } author { login } authorAssociation }
        }
        reviewThreads(last: 16) {
          pageInfo { hasPreviousPage }
          nodes {
            path line originalLine diffSide isOutdated isResolved
            comments(last: 3) {
              pageInfo { hasPreviousPage }
              nodes { state bodyText originalCommit { oid } author { login } authorAssociation }
            }
          }
        }
        commits(last: 1) {
          nodes {
            commit {
              oid
              statusCheckRollup {
                contexts(first: 100) {
                  pageInfo { hasNextPage }
                  nodes {
                    __typename
                    ... on CheckRun { name status conclusion }
                    ... on StatusContext { context state }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
""".trimIndent()

/** Fetch only the selected pull request. A partial GraphQL error can hide a failure, so discard that response. */
internal fun GhRunner.pullFeedback(dir: String, slug: String, number: Int): PullFeedback? {
  if (!slugOk(slug) || number <= 0) return null
  val args = listOf("gh", "api", "graphql", "--hostname", "github.com", "-f", "query=$feedbackQuery",
                    "-f", "owner=${slug.substringBefore('/')}", "-f", "name=${slug.substringAfter('/')}", "-F", "number=$number")
  return when (val result = run(dir, args)) {
    is GhResult.Problem -> null
    is GhResult.Done -> if (result.cut) null else parsePullFeedback(result.output, slug, number, System.currentTimeMillis())
  }
}

private fun JsonObject.obj(key: String) = requireNotNull(this[key] as? JsonObject)
private fun JsonObject.nodes() = requireNotNull(this["nodes"] as? JsonArray).map { requireNotNull(it as? JsonObject) }
private fun JsonObject.text(key: String) = requireNotNull((this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content)
private fun JsonObject.flag(key: String) = requireNotNull((this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull)
private fun JsonObject.number(key: String) = requireNotNull((this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull)
private fun JsonObject.sha() = text("oid").also { require(oid.matches(it)) }
private fun JsonObject.commit(key: String) = if (this[key] == JsonNull) null else obj(key).sha()

private val webAddress = Regex("""(?i)https?://[^\s]+""")
/** A login, a bot login, or a managed login with an underscore and a short code. */
private val login = Regex("""[A-Za-z0-9](?:[A-Za-z0-9_-]{0,63})(?:\[bot])?""")

/** A login that GitHub can give, else null. The value is never shown as more than a name. */
private fun JsonObject.author(): String? =
  ((this["author"] as? JsonObject)?.get("login") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(login::matches)

private fun JsonObject.association(): String? =
  (this["authorAssociation"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(ENUM_VALUE::matches)

internal fun cleanFeedback(value: String): String = safeLine(maskedFeedback(value)).trim()

/** [cleanFeedback] for the path of a file, whose name can be long ([safePath]). */
internal fun cleanFeedbackPath(value: String): String = safePath(maskedFeedback(value)).trim()

private fun maskedFeedback(value: String): String {
  val plain = invisible.replace(value, " ")
  val prose = webAddress.replace(plain) { cleanGitUrl(it.value) }
  return maskBearer(withoutSecrets(prose, emptyList()))
}

private fun String.bounded(max: Int): String = if (length <= max) this else take(max - 1).dropLastWhile { it.isHighSurrogate() } + "…"

private class FeedbackReader(private val head: String) {
  private val comments = mutableListOf<PullFeedbackComment>()
  var commentsPartial = false
  var checksPartial = false

  private fun body(row: JsonObject): String {
    val text = row.text("bodyText")
    if (text.length > 2400) commentsPartial = true
    return cleanFeedback(text.bounded(2400))
  }

  private fun add(row: PullFeedbackComment) {
    if (row.text.isBlank()) return
    if (comments.size == MAX_COMMENTS || row.text.length > 1200) commentsPartial = true
    if (comments.size < MAX_COMMENTS) comments += row.copy(text = row.text.bounded(1200))
  }

  fun comments(pull: JsonObject): List<PullFeedbackComment> {
    val threads = pull.obj("reviewThreads")
    val reviews = pull.obj("reviews")
    commentsPartial = threads.obj("pageInfo").flag("hasPreviousPage") || reviews.obj("pageInfo").flag("hasPreviousPage")
    for (thread in threads.nodes().asReversed()) {
      val path = thread.text("path")
      if (!validCodePath(path) || cleanFeedbackPath(path) != path) {
        commentsPartial = true
        continue
      }
      val side = thread.text("diffSide").also { require(it == "LEFT" || it == "RIGHT") }
      val outdated = thread.flag("isOutdated") || thread["line"] == JsonNull && thread["originalLine"] != JsonNull
      val key = if (outdated || thread["line"] == JsonNull) "originalLine" else "line"
      val line = if (thread[key] == JsonNull) null else thread.number(key).also { require(it > 0) }
      val replies = thread.obj("comments")
      if (replies.obj("pageInfo").flag("hasPreviousPage")) commentsPartial = true
      for (reply in replies.nodes()) {
        if (reply.text("state") != "SUBMITTED") continue
        add(PullFeedbackComment(body(reply), path, line, reply.commit("originalCommit"),
                                outdated, thread.flag("isResolved"), side, reply.author(), reply.association()))
      }
    }
    for (review in reviews.nodes().asReversed()) {
      if (review.text("state") !in setOf("APPROVED", "CHANGES_REQUESTED", "COMMENTED")) continue
      val commit = review.commit("commit")
      add(PullFeedbackComment(body(review), commit = commit, outdated = commit != head,
                              author = review.author(), authorAssociation = review.association()))
    }
    return comments
  }

  fun checks(pull: JsonObject): List<PullFeedbackCheck> {
    val commit = requireNotNull(pull.obj("commits").nodes().singleOrNull()).obj("commit")
    require(commit.sha() == head)
    if (commit["statusCheckRollup"] == JsonNull) return emptyList()
    val contexts = commit.obj("statusCheckRollup").obj("contexts")
    checksPartial = contexts.obj("pageInfo").flag("hasNextPage")
    val checks = contexts.nodes().map { row ->
      val run = row.text("__typename")
      val raw = row.text(if (run == "CheckRun") "name" else "context")
      if (raw.length > 320) checksPartial = true
      val name = cleanFeedback(raw.bounded(320))
      require(name.isNotBlank())
      if (name.length > 160) checksPartial = true
      val label = name.bounded(160)
      when (run) {
        "CheckRun" -> {
          val status = row.text("status")
          val conclusion = if (row["conclusion"] == JsonNull) null else row.text("conclusion")
          require(status.matches(ENUM_VALUE) && (conclusion == null || conclusion.matches(ENUM_VALUE)))
          PullFeedbackCheck(label, status, conclusion)
        }
        "StatusContext" -> when (val state = row.text("state")) {
          "PENDING", "EXPECTED" -> PullFeedbackCheck(label, "PENDING")
          "ERROR", "FAILURE", "SUCCESS" -> PullFeedbackCheck(label, "COMPLETED", state)
          else -> throw IllegalArgumentException()
        }
        else -> throw IllegalArgumentException()
      }
    }
    if (checks.size > MAX_CHECKS) checksPartial = true
    return checks.sortedBy {
      when (it.conclusion) {
        "SUCCESS", "SKIPPED", "NEUTRAL" -> 2
        null -> 1
        else -> 0
      }
    }.take(MAX_CHECKS)
  }
}

private val ENUM_VALUE = Regex("[A-Z_]{1,32}")

internal fun parsePullFeedback(output: String, slug: String, number: Int, readAt: Long): PullFeedback? = try {
  val result = requireNotNull(Json.parseToJsonElement(output) as? JsonObject)
  require("errors" !in result && slugOk(slug) && number > 0)
  val repo = result.obj("data").obj("repository")
  require(repo.text("nameWithOwner").equals(slug, ignoreCase = true))
  val pull = repo.obj("pullRequest")
  require(pull.number("number") == number)
  val head = pull.text("headRefOid").also { require(oid.matches(it)) }
  val rawBranch = pull.text("headRefName").also { require(isBranchName(it)) }
  val branch = cleanFeedback(rawBranch)
  val identity = if (branch == rawBranch) null else branchId(rawBranch)
  val reader = FeedbackReader(head)
  val comments = reader.comments(pull)
  val checks = reader.checks(pull)
  PullFeedback(slug, number, head, readAt, comments, checks, reader.commentsPartial, reader.checksPartial, branch, identity)
}
catch (_: IllegalArgumentException) {
  null
}
