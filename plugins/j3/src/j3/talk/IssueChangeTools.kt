package j3.talk

import j3.permissions.PermissionMode
import j3.threads.J3Thread
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

internal const val ISSUE_TITLE_MAX = 256
internal const val ISSUE_CHANGE_BODY_MAX = 20_000
internal const val ISSUE_LABELS_MAX = 10
internal const val ISSUE_CHANGES_PER_HOUR = 20
internal const val ISSUE_CHANGES_STORED_MAX = 200
private val CHANGE_REQ_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val MENTION_RE = Regex("@([A-Za-z0-9][A-Za-z0-9-]{0,38})")
private val CHANGE_JSON = Json { ignoreUnknownKeys = true }

@Serializable
enum class IssueAct {
  CREATE, EDIT, COMMENT, CLOSE, REOPEN, MOVE;

  companion object {
    fun parse(raw: String?): IssueAct? = when (raw?.lowercase()) {
      "create" -> CREATE
      "edit" -> EDIT
      "comment" -> COMMENT
      "close" -> CLOSE
      "reopen" -> REOPEN
      "move" -> MOVE
      else -> null
    }
  }
}

@Serializable
enum class IssueChangeStatus {
  PENDING_CARD,
  SENDING,
  SUCCEEDED,
  FAILED_NOT_SENT,
  NOT_KNOWN,
  CANCELLED,
}

/** What "Don't ask again in this thread" is bound to (#92). Never shared across threads. */
@Serializable
data class IssueAutoGrant(
  val repoId: String,
  val accountHash: String,
  val isPublic: Boolean,
  val boardId: String? = null,
) {
  /** True when the grant still covers the exact repo, account, visibility (never private->public), and optional board. */
  fun covers(repoId: String, accountHash: String, isPublic: Boolean, requiredBoardId: String?): Boolean {
    if (this.repoId != repoId || this.accountHash != accountHash) return false
    // A private repo that became public ends the grant immediately.
    if (!this.isPublic && isPublic) return false
    if (requiredBoardId != null && this.boardId != requiredBoardId) return false
    return true
  }
}

/** Exact snapshot of the change shown to the user (or sent in Full access) and stored for write-ahead crash recovery. */
@Serializable
data class IssueChangeRecord(
  val id: String,
  val requestId: String,
  val act: IssueAct,
  val repo: String,
  val repoId: String,
  val accountHash: String,
  val isPublic: Boolean,
  val number: Int? = null,
  val title: String? = null,
  val bodyHash: String? = null,
  val titleHash: String? = null,
  val labels: List<String> = emptyList(),
  /** True when `labels` was explicitly passed (so `edit` with `labels: []` clears all labels on GitHub). */
  val labelsPresent: Boolean = false,
  val expectedVersion: String? = null,
  val boardId: String? = null,
  val fromColumn: String? = null,
  val toColumn: String? = null,
  val stepOneDone: Boolean = false,
  val status: IssueChangeStatus = IssueChangeStatus.PENDING_CARD,
  val createdAt: Long = 0L,
  /** Timestamp when j3 actually began sending to GitHub (used for send-time hourly rate limiting). */
  val sentAt: Long? = null,
  val url: String? = null,
  val resultLine: String? = null,
  val canTryAgain: Boolean = false,
  val bodyShown: String? = null,
  val contentHash: String = "",
  /** The title of the issue, and for an edit its text, as they were on GitHub when the agent asked: for the card. */
  val issueTitle: String? = null,
  val oldBody: String? = null,
  /** The board of the project at that time: what "Don't ask again" is for, and what a card of a move names. */
  val projectBoardId: String? = null,
  val boardTitle: String? = null,
  val boardOwner: String? = null,
  /** The agent that asked: the thread can have another one by the time the card is read. */
  val agentId: String? = null,
  val agentName: String? = null,
  /** An earlier change with the same text is not known. */
  val duplicateWarning: Boolean = false,
  /** The user was asked by a card. */
  val asked: Boolean = false,
  /** How often the user pressed `Try again`. */
  val attempts: Int = 0,
  /** Its end was said, in the conversation and to the agent. */
  val told: Boolean = false,
  /** The message of the turn that asked for it. */
  val sourceKey: String? = null,
  /** `gh` is not signed in: that is why it was not sent. */
  val signedOut: Boolean = false,
  /** The user pressed, and j3 looks at GitHub before it sends. Nothing went so far. */
  val underway: Boolean = false,
)

/** Whether a change may go, asked in one step with noting that it goes, right before `gh` starts. */
internal sealed interface IssueClaim {
  data object Goes : IssueClaim

  /** It went away meanwhile: with a settled thread, a rewind or a deletion. Nothing is said of it. */
  data object Gone : IssueClaim

  /** It may not go without a question any more: it waits on its card. */
  data object Asks : IssueClaim
  data class Refused(val line: String) : IssueClaim
}

/** Whether [record] may go in [thread] as that is now. [pressed]: the user pressed for exactly this change; else the mode or the permission lets it go. */
internal fun mayGoNow(thread: J3Thread, record: IssueChangeRecord, pressed: Boolean): IssueClaim = when {
  thread.archivedAt != null || thread.state == j3.threads.ThreadState.SETTLED -> IssueClaim.Gone
  thread.permissionMode == PermissionMode.PLAN -> IssueClaim.Refused(issueWord("end.plan"))
  pressed || thread.permissionMode == PermissionMode.FULL_ACCESS || thread.issueAutoGrant?.covers(record.repoId, record.accountHash, record.isPublic, record.boardId) == true -> IssueClaim.Goes
  else -> IssueClaim.Asks
}

/** [record] as [claim] left it, when it does not go: null when it goes. */
internal fun notClaimed(record: IssueChangeRecord, claim: IssueClaim, persist: (IssueChangeRecord) -> Unit): IssueChangeRecord? = when (claim) {
  IssueClaim.Goes -> null
  IssueClaim.Gone -> record.copy(status = IssueChangeStatus.CANCELLED, told = true)
  IssueClaim.Asks -> record.copy(asked = true, underway = false)
  is IssueClaim.Refused -> record.copy(status = IssueChangeStatus.FAILED_NOT_SENT, resultLine = claim.line, canTryAgain = false, bodyShown = record.bodyShown?.take(200)).also(persist)
}

/** Live GitHub context queried at validation and again right before pressing a card button. */
data class IssueRepoContext(
  val repo: String,
  val repoId: String,
  val accountHash: String,
  val isPublic: Boolean,
  val currentVersion: String? = null,
  val boardId: String? = null,
  val isPullRequest: Boolean = false,
  val issueTitle: String? = null,
  val issueBody: String? = null,
)

private val VERSION_HEX = Regex("^[0-9a-f]{16,64}$")

private fun hasBadIssueChars(raw: String): Boolean =
  !Charsets.UTF_8.newEncoder().canEncode(raw) ||
    raw.any {
      (it.isISOControl() && it != '\n' && it != '\t') ||
        (it.category == CharCategory.FORMAT && it != '\u200D') ||
        it == '\u2028' || it == '\u2029'
    }

private fun containsSecret(raw: String, mask: (String) -> String): Boolean =
  maskSecrets(maskBearer(withoutSecrets(mask(raw), emptyList()))) != raw

internal fun mentionedHandles(text: String?): List<String> =
  if (text.isNullOrBlank()) emptyList() else MENTION_RE.findAll(text).map { "@${it.groupValues[1]}" }.distinct().take(10).toList()

internal fun changeContentHash(
  act: IssueAct,
  number: Int?,
  title: String?,
  body: String?,
  labels: List<String>,
  column: String?,
  labelsPresent: Boolean = labels.isNotEmpty(),
): String = sha256Hex(
  buildJsonObject {
    // A new issue with no labels or no text is the same whether that was said or not. An edit takes them away.
    val labelsPresent = if (act == IssueAct.CREATE) labels.isNotEmpty() else labelsPresent
    val body = if (act == IssueAct.CREATE) body?.takeIf { it.isNotEmpty() } else body
    put("act", act.name)
    if (number != null) put("number", number)
    put("titlePresent", title != null)
    if (title != null) put("title", title)
    put("bodyPresent", body != null)
    if (body != null) put("body", body)
    put("labelsPresent", labelsPresent)
    put("labels", JsonArray(labels.sorted().map { JsonPrimitive(it) }))
    if (column != null) put("column", column)
  }.toString(),
)

/**
 * Bound stored issue change records to [max] while preserving all unresolved records
 * (`PENDING_CARD`, `SENDING`, `NOT_KNOWN`). Oldest settled records are evicted first.
 */
internal fun boundIssueChanges(records: List<IssueChangeRecord>, max: Int = ISSUE_CHANGES_STORED_MAX): List<IssueChangeRecord> {
  if (records.size <= max) return records
  val unresolved = records.withIndex().filter {
    it.value.status == IssueChangeStatus.PENDING_CARD ||
      it.value.status == IssueChangeStatus.SENDING ||
      it.value.status == IssueChangeStatus.NOT_KNOWN
  }.map { it.index }.toSet()
  val remainingSlots = (max - unresolved.size).coerceAtLeast(0)
  val keptSettled = records.withIndex()
    .filter { it.index !in unresolved }
    .takeLast(remainingSlots)
    .map { it.index }
    .toSet()
  val keep = unresolved + keptSettled
  return records.filterIndexed { idx, _ -> idx in keep }
}

private fun recentSendCount(records: List<IssueChangeRecord>, now: Long): Int {
  val hourAgo = now - 3_600_000L
  return records.count { r ->
    r.status != IssueChangeStatus.CANCELLED && r.sentAt != null && r.sentAt >= hourAgo
  }
}

/** Close open `PENDING_CARD` records as cancelled and convert interrupted `SENDING` records to `NOT_KNOWN`. */
internal fun closePendingIssueCardsOnRestart(records: List<IssueChangeRecord>): List<IssueChangeRecord> =
  records.map { r ->
    when (r.status) {
      IssueChangeStatus.PENDING_CARD -> r.copy(status = IssueChangeStatus.CANCELLED, resultLine = issueWord("end.closed"), canTryAgain = false, oldBody = null)
      IssueChangeStatus.SENDING -> r.copy(status = IssueChangeStatus.NOT_KNOWN, resultLine = issueWord("end.unknown.closed"), canTryAgain = false)
      else -> r
    }
  }

/** True when a `gh` failure guarantees nothing was sent (so `Try again` may be offered). Timeouts never qualify. */
internal fun mayOfferTryAgain(fail: GhFailure): Boolean = when (fail) {
  GhFailure.NOT_INSTALLED, GhFailure.NO_NETWORK, GhFailure.AUTH_LOST, GhFailure.NO_SCOPE, GhFailure.FORBIDDEN, GhFailure.NOT_FOUND, GhFailure.RATE_LIMITED -> true
  GhFailure.TIMED_OUT, GhFailure.OVERSIZED, GhFailure.OTHER, GhFailure.NONE -> false
}

internal sealed interface IssueChangeDecision {
  data class Refused(val message: String) : IssueChangeDecision
  data class Replay(val record: IssueChangeRecord) : IssueChangeDecision
  data class NeedsCard(val record: IssueChangeRecord, val duplicateWarning: Boolean) : IssueChangeDecision
  data class SendNow(val record: IssueChangeRecord) : IssueChangeDecision
}

/**
 * Validate an `issue_change` call and decide whether to refuse, replay, show a card (F5), or send immediately (Full access / grant).
 * Never sends modified text if secret masking changes anything.
 */
internal fun evaluateIssueChange(
  mode: PermissionMode,
  isReview: Boolean,
  args: JsonObject,
  context: IssueRepoContext,
  existingRecords: List<IssueChangeRecord>,
  grant: IssueAutoGrant?,
  mask: (String) -> String,
  now: Long,
  allowMove: Boolean = false,
  /** The ids of requests whose records are not kept any more. */
  pastRequests: Set<String> = emptySet(),
): IssueChangeDecision {
  fun refuse(msg: String) = IssueChangeDecision.Refused(msg)
  if (isReview) return refuse("Review threads cannot change GitHub issues.")
  if (mode == PermissionMode.PLAN) return refuse("Plan threads cannot change GitHub issues.")
  val allowedKeys = setOf("act", "number", "title", "body", "labels", "column", "version", "request_id")
  if (args.keys.any { it !in allowedKeys }) return refuse("Unexpected argument for issue_change.")
  val act = IssueAct.parse((args["act"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    ?: return refuse("Supply act as create, edit, comment, close, reopen" + (if (allowMove) " or move." else "."))
  if (act == IssueAct.MOVE && !allowMove) return refuse("Moving issues on a board is not available yet.")
  val allowedForAct = when (act) {
    IssueAct.CREATE -> setOf("act", "title", "body", "labels", "request_id")
    IssueAct.EDIT -> setOf("act", "number", "title", "body", "labels", "version", "request_id")
    IssueAct.COMMENT -> setOf("act", "number", "body", "request_id")
    IssueAct.CLOSE, IssueAct.REOPEN -> setOf("act", "number", "version", "request_id")
    IssueAct.MOVE -> setOf("act", "number", "column", "version", "request_id")
  }
  val unused = args.keys.firstOrNull { it !in allowedForAct }
  if (unused != null) return refuse("Argument '$unused' is not used for ${act.name.lowercase()}.")
  val requestId = (args["request_id"] as? JsonPrimitive)?.takeIf { it.isString && CHANGE_REQ_ID.matches(it.content) }?.content
    ?: return refuse("Supply a valid request_id (1 to 64 letters, digits, - or _).")
  if (containsSecret(requestId, mask)) return refuse("Take out what looks like a secret from request_id.")

  val number = if (act == IssueAct.CREATE) null else {
    (args["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
      ?: return refuse("Supply a positive issue number.")
  }
  val title = if ("title" in args) {
    val t = (args["title"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length in 1..ISSUE_TITLE_MAX }?.content
      ?: return refuse("Supply a title of 1 to $ISSUE_TITLE_MAX characters.")
    if ('\n' in t || '\r' in t) return refuse("The title cannot contain line breaks.")
    if (hasBadIssueChars(t)) return refuse("The title contains forbidden control or direction characters.")
    if (containsSecret(t, mask)) return refuse(issueWord("end.secret"))
    t
  }
  else null
  val body = if ("body" in args) {
    val b = (args["body"] as? JsonPrimitive)?.takeIf { it.isString && it.content.length <= ISSUE_CHANGE_BODY_MAX }?.content
      ?: return refuse("Supply a body of at most $ISSUE_CHANGE_BODY_MAX characters.")
    if (hasBadIssueChars(b)) return refuse("The text contains forbidden control or direction characters.")
    if (containsSecret(b, mask)) return refuse(issueWord("end.secret"))
    b
  }
  else null
  val labelsPresent = "labels" in args
  val labels = if (labelsPresent) {
    val arr = args["labels"] as? JsonArray ?: return refuse("Labels must be a list of at most $ISSUE_LABELS_MAX names.")
    if (arr.size > ISSUE_LABELS_MAX) return refuse("Supply at most $ISSUE_LABELS_MAX labels.")
    val list = arr.map { el ->
      val l = (el as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 100 }?.content
        ?: return refuse("Each label must be a non-empty string.")
      if (hasBadIssueChars(l) || containsSecret(l, mask)) return refuse(issueWord("end.secretLabel"))
      l
    }
    list
  }
  else emptyList()
  val column = if ("column" in args) {
    val c = (args["column"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 100 }?.content
      ?: return refuse("Supply a valid column name.")
    if (hasBadIssueChars(c) || containsSecret(c, mask)) return refuse(issueWord("end.secretColumn"))
    c
  }
  else null
  if (act == IssueAct.CREATE && title.isNullOrBlank()) return refuse("Supply a non-empty title to create an issue.")
  if (act == IssueAct.COMMENT && body.isNullOrBlank()) return refuse("Supply a non-empty body to comment on an issue.")
  if (act == IssueAct.EDIT && title == null && body == null && !labelsPresent) {
    return refuse("Supply at least one of title, body or labels to edit an issue.")
  }
  val version = (args["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content
  if (version != null && !VERSION_HEX.matches(version)) {
    return refuse("Supply a valid version from issue_read.")
  }
  if (act in setOf(IssueAct.EDIT, IssueAct.CLOSE, IssueAct.REOPEN, IssueAct.MOVE) && version.isNullOrBlank()) {
    return refuse("Supply the version from issue_read before changing this issue.")
  }
  if (act == IssueAct.MOVE && (context.boardId.isNullOrBlank() || column.isNullOrBlank())) {
    return refuse("A project board and destination column are required to move an issue.")
  }

  // Per-thread lifetime request_id idempotency.
  val cHash = changeContentHash(act, number, title, body, labels, column, labelsPresent = labelsPresent)
  existingRecords.firstOrNull { it.requestId == requestId }?.let { prev ->
    return if (prev.contentHash == cHash) IssueChangeDecision.Replay(prev)
    else refuse("This request_id was already used for a different change.")
  }

  if (requestId in pastRequests) return refuse("This request_id was already used.")

  // Rate limit: 20 changes per hour per thread across all modes.
  val hourAgo = now - 3_600_000L
  val recentCount = existingRecords.count { it.status != IssueChangeStatus.CANCELLED && (it.sentAt ?: it.createdAt) >= hourAgo }
  if (recentCount >= ISSUE_CHANGES_PER_HOUR) {
    return refuse(issueWord("end.limit", ISSUE_CHANGES_PER_HOUR))
  }

  // Unresolved earlier change with identical text forces a card even in Full access.
  val hasUnresolvedDuplicate = existingRecords.any {
    (it.status == IssueChangeStatus.NOT_KNOWN || it.status == IssueChangeStatus.SENDING) &&
      it.repoId == context.repoId && it.number == number && it.contentHash == cHash
  }
  val requiredBoard = if (act == IssueAct.MOVE) context.boardId else null
  val granted = grant?.covers(context.repoId, context.accountHash, context.isPublic, requiredBoard) == true
  val record = IssueChangeRecord(
    id = UUID.randomUUID().toString(),
    requestId = requestId,
    act = act,
    repo = context.repo,
    repoId = context.repoId,
    accountHash = context.accountHash,
    isPublic = context.isPublic,
    number = number,
    title = title,
    titleHash = title?.let(::sha256Hex),
    bodyHash = body?.let(::sha256Hex),
    labels = labels,
    labelsPresent = labelsPresent,
    expectedVersion = version,
    boardId = requiredBoard,
    toColumn = column,
    status = IssueChangeStatus.PENDING_CARD,
    createdAt = now,
    bodyShown = body,
    contentHash = cHash,
  )
  return if ((mode == PermissionMode.FULL_ACCESS || granted) && !hasUnresolvedDuplicate) {
    IssueChangeDecision.SendNow(record)
  }
  else {
    IssueChangeDecision.NeedsCard(record, duplicateWarning = hasUnresolvedDuplicate)
  }
}

/**
 * Revalidate everything right before sending on button press.
 * Returns null when safe to send, or the exact user-facing refusal line.
 */
internal fun revalidateBeforeSend(
  record: IssueChangeRecord,
  liveMode: PermissionMode,
  liveContext: IssueRepoContext,
  /** True when the user pressed the card button directly; false for automatic Full access / grant execution. */
  userPressedCard: Boolean = true,
  hasValidGrant: Boolean = false,
): String? {
  if (liveMode == PermissionMode.PLAN) return issueWord("end.plan")
  if (!userPressedCard && liveMode != PermissionMode.FULL_ACCESS && !hasValidGrant) {
    return issueWord("end.noGrant")
  }
  if (liveContext.isPullRequest) return issueWord("end.isPull", record.number ?: "")
  // The change goes to the name on the card: it has to be the name of the repository that was looked at.
  if (liveContext.repoId != record.repoId || !liveContext.repo.equals(record.repo, ignoreCase = true)) return issueWord("end.otherRepo")
  if (liveContext.accountHash != record.accountHash) return issueWord("end.otherAccount")
  if (!record.isPublic && liveContext.isPublic) return issueWord("end.public", record.repo)
  if (record.boardId != null && liveContext.boardId != record.boardId) return issueWord("end.otherBoard")
  if (record.expectedVersion != null) {
    val live = liveContext.currentVersion
    val matches = when {
      live == null -> false
      record.act == IssueAct.MOVE -> live == record.expectedVersion
      record.expectedVersion.length == 32 && live.length == 32 -> live.take(16) == record.expectedVersion.take(16)
      else -> live == record.expectedVersion
    }
    if (!matches) {
      return issueWord("end.changed", record.number ?: "")
    }
  }
  return null
}

/**
 * Execute a validated change ONCE using stdin for text (never argv!).
 * Verifies record status, body hash, and secret masking before flushing `SENDING` and invoking `gh`.
 * Never repeats a failed/timed-out request automatically.
 */
internal fun executeIssueChangeOnce(
  record: IssueChangeRecord,
  body: String?,
  persist: (IssueChangeRecord) -> Unit,
  mask: (String) -> String = { it },
  title: String? = record.title,
  labels: List<String> = record.labels,
  column: String? = record.toColumn,
  labelsPresent: Boolean = record.labelsPresent,
  now: Long = System.currentTimeMillis(),
  /** Notes that the record it gets is on its way, if it may go. */
  claim: (sending: IssueChangeRecord) -> IssueClaim = { persist(it); IssueClaim.Goes },
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): IssueChangeRecord {
  if (record.status != IssueChangeStatus.PENDING_CARD) {
    return record
  }
  if (record.act == IssueAct.MOVE) {
    val bad = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = issueWord("end.noRunner"),
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(bad)
    return bad
  }
  val hashMismatch =
    (record.contentHash.isNotEmpty() && changeContentHash(record.act, record.number, title, body, labels, column, labelsPresent = labelsPresent) != record.contentHash) ||
      (record.bodyHash != null && body?.let(::sha256Hex) != record.bodyHash) ||
      (record.titleHash != null && title?.let(::sha256Hex) != record.titleHash)
  if (hashMismatch) {
    val bad = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = issueWord("end.textChanged"),
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(bad)
    return bad
  }
  val secretFound =
    (title != null && containsSecret(title, mask)) ||
      (body != null && containsSecret(body, mask)) ||
      labels.any { containsSecret(it, mask) } ||
      (column != null && containsSecret(column, mask))
  if (secretFound) {
    val bad = record.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = issueWord("end.secret"),
      canTryAgain = false,
      bodyShown = record.bodyShown?.take(200),
    )
    persist(bad)
    return bad
  }
  // Retain full body while SENDING or retryable so TRY_AGAIN keeps the exact hash.
  val sending = record.copy(
    status = IssueChangeStatus.SENDING,
    sentAt = now,
    bodyShown = body, underway = false,
  )
  val (args, stdin) = buildGhChangeCommand(record, title, body, labels, labelsPresent)
  // No other command of gh stands between the claim and this one.
  val (res, fail) = synchronized(oneGhAtATime) {
    notClaimed(record, claim(sending), persist)?.let { return it }
    runner(args, stdin)
  }
  if (res == null || fail != GhFailure.NONE) {
    val isUnknown = fail == GhFailure.TIMED_OUT || fail == GhFailure.OVERSIZED || fail == GhFailure.OTHER
    val canRetry = mayOfferTryAgain(fail)
    val line = when {
      isUnknown -> unknownWords(record.act)
      fail == GhFailure.NOT_INSTALLED -> issueWord("end.noGh")
      fail == GhFailure.AUTH_LOST -> issueWord("end.signedOut")
      fail == GhFailure.FORBIDDEN -> issueWord("end.noRight", record.repo)
      fail == GhFailure.NO_NETWORK -> issueWord("end.offline")
      fail == GhFailure.RATE_LIMITED -> issueWord("end.rate")
      else -> issueWord("end.failed")
    }
    val ended = sending.copy(
      status = if (isUnknown) IssueChangeStatus.NOT_KNOWN else IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = line,
      canTryAgain = canRetry, signedOut = fail == GhFailure.AUTH_LOST,
      bodyShown = if (canRetry) sending.bodyShown else sending.bodyShown?.take(200),
    )
    persist(ended)
    return ended
  }

  val obj = try { CHANGE_JSON.parseToJsonElement(res.stdout).jsonObject } catch (_: Exception) { null }
  val url = obj?.get("html_url")?.jsonPrimitive?.content
  // Only a new issue has to say its number: the answer to a comment has an id of its own.
  if (url.isNullOrBlank() || (record.act == IssueAct.CREATE && obj["number"]?.jsonPrimitive?.intOrNull == null)) {
    val unknown = sending.copy(
      status = IssueChangeStatus.NOT_KNOWN,
      resultLine = unknownWords(record.act),
      canTryAgain = false,
      bodyShown = sending.bodyShown?.take(200),
    )
    persist(unknown)
    return unknown
  }
  val num = obj?.get("number")?.jsonPrimitive?.intOrNull ?: record.number
  val okLine = doneWords(record.act, num, if (record.act == IssueAct.CREATE) title else null, column)
  val done = sending.copy(
    status = IssueChangeStatus.SUCCEEDED,
    number = num,
    url = url,
    resultLine = okLine,
    canTryAgain = false,
    bodyShown = sending.bodyShown?.take(200),
  )
  persist(done)
  return done
}

/** `Created #214 Totals are rounded per line`. */
internal fun doneWords(act: IssueAct, number: Int?, title: String?, column: String?): String =
  issueWord("done.${act.name.lowercase()}", "${number ?: ""}", if (act == IssueAct.MOVE) column.orEmpty() else title.orEmpty()).trim()

/** GitHub did not say whether it made the change [act]. */
internal fun unknownWords(act: IssueAct): String = issueWord(if (act == IssueAct.COMMENT) "unknown.comment" else if (act == IssueAct.CREATE) "unknown.create" else "unknown.change")

private fun buildGhChangeCommand(
  record: IssueChangeRecord,
  title: String?,
  body: String?,
  labels: List<String>,
  labelsPresent: Boolean,
): Pair<List<String>, String?> {
  val payload = buildJsonObject {
    if (title != null) put("title", title)
    if (body != null) put("body", body)
    when (record.act) {
      IssueAct.CLOSE -> put("state", "closed")
      IssueAct.REOPEN -> put("state", "open")
      else -> Unit
    }
    if (labelsPresent || labels.isNotEmpty()) put("labels", JsonArray(labels.map { JsonPrimitive(it) }))
  }.toString()
  return when (record.act) {
    IssueAct.CREATE -> listOf("api", "--hostname", "github.com", "-X", "POST", "repos/${record.repo}/issues", "--input", "-") to payload
    IssueAct.EDIT, IssueAct.CLOSE, IssueAct.REOPEN -> listOf("api", "--hostname", "github.com", "-X", "PATCH", "repos/${record.repo}/issues/${record.number}", "--input", "-") to payload
    IssueAct.COMMENT -> listOf("api", "--hostname", "github.com", "-X", "POST", "repos/${record.repo}/issues/${record.number}/comments", "--input", "-") to payload
    IssueAct.MOVE -> error("IssueAct.MOVE must not go through buildGhChangeCommand; use executeBoardMoveTwoStep.")
  }
}

/**
 * One short sentence telling the agent what came of an issue change card (#92).
 * Pure function: returns null while the card is still pending or sending.
 */
internal fun issueChangeAgentSentence(record: IssueChangeRecord): String? = when (record.status) {
  IssueChangeStatus.SUCCEEDED -> {
    val what = when (record.act) {
      IssueAct.CREATE -> "Created #${record.number ?: ""}".trim()
      IssueAct.EDIT -> "Saved #${record.number ?: ""}".trim()
      IssueAct.COMMENT -> "Commented on #${record.number ?: ""}".trim()
      IssueAct.CLOSE -> "Closed #${record.number ?: ""}".trim()
      IssueAct.REOPEN -> "Reopened #${record.number ?: ""}".trim()
      IssueAct.MOVE -> "Moved #${record.number ?: ""} to ${record.toColumn.orEmpty()}".trim()
    }
    if (!record.url.isNullOrBlank()) "Posted: $what (${record.url})." else "Posted: $what."
  }
  IssueChangeStatus.FAILED_NOT_SENT -> {
    if (record.act == IssueAct.MOVE && record.stepOneDone) {
      val target = record.number?.let { "#$it" } ?: "The issue"
      "$target was added to the board, but not moved to ${record.toColumn.orEmpty()}."
    }
    else {
      val reason = record.resultLine?.removePrefix("Not posted. ")?.removePrefix("Not moved. ")?.trimEnd('.')
        ?: "the change was refused"
      "Not posted because $reason."
    }
  }
  IssueChangeStatus.NOT_KNOWN -> {
    val target = record.number?.let { "#$it" } ?: "the change"
    if (record.act == IssueAct.MOVE && record.stepOneDone) {
      "$target is on the board now, but not known whether it moved to ${record.toColumn.orEmpty()}: look first."
    }
    else {
      "Not known whether $target was posted on ${record.repo}: look first."
    }
  }
  IssueChangeStatus.CANCELLED -> {
    if (record.resultLine == issueWord("end.closed")) "Not posted because j3 was closed."
    else "Cancelled by the user; nothing was posted."
  }
  IssueChangeStatus.PENDING_CARD, IssueChangeStatus.SENDING -> null
}

/** Button actions on an F5 issue change card (#92). */
enum class IssueCardAction {
  CONFIRM,
  CANCEL,
  DONT_ASK_AGAIN,
  TRY_AGAIN,
}

private val issueCardActionLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

internal fun issueThreadLock(threadId: String): Any =
  issueCardActionLocks.computeIfAbsent(threadId) { Any() }

/**
 * Single headless entry point for F5 card button presses (#92).
 * Atomically checks record state, revalidates live mode/repo/account/visibility/board/version,
 * persists `SENDING` before calling `gh`, and only stores "Don't ask again" when confirmation passes.
 */
internal fun handleIssueCardAction(
  store: j3.threads.ThreadStore,
  threadId: String,
  recordId: String,
  action: IssueCardAction,
  mask: () -> (String) -> String,
  title: String? = null,
  body: String? = null,
  labels: List<String>? = null,
  column: String? = null,
  now: Long = System.currentTimeMillis(),
  boardMeta: (IssueChangeRecord) -> Pair<IssueBoardMeta?, GhFailure> = { IssueBoardMeta() to GhFailure.NONE },
  currentBoardId: (() -> String?)? = null,
  fetchContext: (IssueChangeRecord) -> Pair<IssueRepoContext?, GhFailure>,
  runner: (args: List<String>, stdin: String?) -> Pair<GhCommandOutput?, GhFailure>,
): IssueChangeRecord? = synchronized(issueThreadLock(threadId)) {
  val thread = store.get(threadId) ?: return@synchronized null
  val existing = thread.issueChanges.firstOrNull { it.id == recordId } ?: return@synchronized null

  // What went away meanwhile stays so.
  fun updateRecord(updated: IssueChangeRecord) = store.setIssueChanges(threadId) { list ->
    list.map { if (it.id == updated.id && it.attempts == updated.attempts && (it.status == IssueChangeStatus.PENDING_CARD || it.status == IssueChangeStatus.SENDING)) updated.copy(underway = false) else it }
  }

  if (action == IssueCardAction.CANCEL) {
    if (existing.status != IssueChangeStatus.PENDING_CARD) return@synchronized existing
    val cancelled = existing.copy(status = IssueChangeStatus.CANCELLED, resultLine = issueWord("end.cancel"), canTryAgain = false, bodyShown = existing.bodyShown?.take(200))
    updateRecord(cancelled)
    return@synchronized cancelled
  }

  val working = when (action) {
    IssueCardAction.TRY_AGAIN -> {
      if (existing.status != IssueChangeStatus.FAILED_NOT_SENT || !existing.canTryAgain) return@synchronized existing
      // The user who never saw its text sees it first, unless it may go without a question.
      val again = existing.copy(status = IssueChangeStatus.PENDING_CARD, resultLine = null, canTryAgain = false, told = false, signedOut = false, attempts = existing.attempts + 1,
                                asked = existing.asked || mayGoNow(thread, existing, pressed = false) != IssueClaim.Goes)
      store.setIssueChanges(threadId) { list -> list.map { if (it == existing) again.copy(underway = again.asked == existing.asked) else it } }
      if (store.get(threadId)?.issueChanges?.none { it.id == recordId && it.attempts == again.attempts } != false) return@synchronized existing
      if (again.asked != existing.asked) return@synchronized again
      again
    }
    IssueCardAction.CONFIRM, IssueCardAction.DONT_ASK_AGAIN -> {
      if (existing.status != IssueChangeStatus.PENDING_CARD) return@synchronized existing
      // Pressed on its card: the user saw it.
      val seen = existing.copy(asked = true)
      store.setIssueChanges(threadId) { list -> list.map { if (it == existing) seen.copy(underway = true) else it } }
      seen
    }
    IssueCardAction.CANCEL -> return@synchronized existing
  }

  val pressed = working.asked || action != IssueCardAction.TRY_AGAIN
  fun claim(sending: IssueChangeRecord): IssueClaim = store.claimIssue(threadId, sending.copy(sentAt = System.currentTimeMillis())) { mayGoNow(it, sending, pressed) }

  // Send-time hourly limit check under thread lock (prevents confirming 20 old cards + 20 new cards).
  if (recentSendCount(thread.issueChanges, now) >= ISSUE_CHANGES_PER_HOUR) {
    val limited = working.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = issueWord("end.limit", ISSUE_CHANGES_PER_HOUR),
      canTryAgain = false,
      bodyShown = working.bodyShown?.take(200),
    )
    updateRecord(limited)
    return@synchronized limited
  }

  // Fetch board metadata BEFORE final validation so permission mode is checked after all blocking reads (C2).
  val fetchedBoard = if (working.act == IssueAct.MOVE) {
    val (meta, bFail) = boardMeta(working)
    if (meta == null || bFail != GhFailure.NONE) {
      val canRetry = mayOfferTryAgain(bFail)
      val failed = working.copy(
        status = IssueChangeStatus.FAILED_NOT_SENT,
        resultLine = issueWord("end.notMoved", ghErrorSentence(bFail)),
        canTryAgain = canRetry,
        bodyShown = if (canRetry) working.bodyShown else working.bodyShown?.take(200),
      )
      updateRecord(failed)
      return@synchronized failed
    }
    meta
  }
  else null

  val (liveContext, ctxFail) = fetchContext(working)
  // Re-read thread and mode AFTER the blocking GitHub fetches (C1/C2).
  val freshThread = store.get(threadId) ?: return@synchronized existing
  val liveMode = freshThread.permissionMode
  if (liveContext == null || ctxFail != GhFailure.NONE) {
    val line = when (ctxFail) {
      GhFailure.NOT_INSTALLED -> issueWord("end.noGh")
      GhFailure.AUTH_LOST -> issueWord("end.signedOut")
      GhFailure.NO_NETWORK, GhFailure.TIMED_OUT -> issueWord("end.offline")
      GhFailure.RATE_LIMITED -> issueWord("end.rate")
      else -> issueWord("end.notChecked")
    }
    // Only read so far: nothing can have been sent, whatever it was.
    val canRetry = mayOfferTryAgain(ctxFail) || ctxFail == GhFailure.TIMED_OUT
    val failed = working.copy(
      status = IssueChangeStatus.FAILED_NOT_SENT,
      resultLine = line,
      canTryAgain = canRetry, signedOut = ctxFail == GhFailure.AUTH_LOST,
      bodyShown = if (canRetry) working.bodyShown else working.bodyShown?.take(200),
    )
    updateRecord(failed)
    return@synchronized failed
  }

  val refusal = revalidateBeforeSend(
    record = working,
    liveMode = liveMode,
    liveContext = liveContext,
    userPressedCard = true,
    hasValidGrant = false,
  )
  if (refusal != null) {
    // Any repo/account/visibility/board mismatch invalidates the thread's auto-grant immediately.
    val grant = freshThread.issueAutoGrant
    if (grant != null && !grant.covers(liveContext.repoId, liveContext.accountHash, liveContext.isPublic, working.boardId)) {
      store.setIssueAutoGrant(threadId, null)
    }
    val failed = working.copy(status = IssueChangeStatus.FAILED_NOT_SENT, resultLine = refusal, canTryAgain = false, bodyShown = working.bodyShown?.take(200))
    updateRecord(failed)
    return@synchronized failed
  }

  val effectiveTitle = title ?: working.title
  val effectiveLabels = labels ?: working.labels
  val effectiveColumn = column ?: working.toColumn
  val effectiveMask = mask()
  val ended = if (working.act == IssueAct.MOVE) {
    val meta = fetchedBoard!!
    if (effectiveColumn.isNullOrBlank()) {
      val failed = working.copy(
        status = IssueChangeStatus.FAILED_NOT_SENT,
        resultLine = issueWord("end.noColumn"),
        canTryAgain = false,
      )
      updateRecord(failed)
      failed
    }
    else {
      executeBoardMoveRecord(
        record = working.copy(sentAt = now),
        meta = meta,
        targetColumn = effectiveColumn,
        persist = ::updateRecord,
        mask = effectiveMask,
        stillAllowed = {
          val modeNow = store.get(threadId)?.permissionMode
          when {
            modeNow == null -> "The thread was removed."
            modeNow == PermissionMode.PLAN -> "This thread is in Plan mode now."
            currentBoardId != null && currentBoardId() != working.boardId -> "The project's board changed."
            else -> null
          }
        },
        claim = ::claim,
        runner = runner,
      )
    }
  }
  else {
    executeIssueChangeOnce(
      record = working,
      body = body ?: working.bodyShown,
      persist = ::updateRecord,
      mask = effectiveMask,
      title = effectiveTitle,
      labels = effectiveLabels,
      column = effectiveColumn,
      labelsPresent = working.labelsPresent,
      now = now,
      claim = ::claim,
      runner = runner,
    )
  }
  // C3 & I2: Save "Don't ask again" grant ONLY after the confirmed operation succeeds
  // and only if the project's board has not changed in the meantime.
  // It is for the board that the card named, with none for a project that had none.
  val promised = working.boardId ?: working.projectBoardId
  val boardUnchanged = currentBoardId == null || currentBoardId() == promised
  if (action == IssueCardAction.DONT_ASK_AGAIN && ended.status == IssueChangeStatus.SUCCEEDED && boardUnchanged) {
    val grant = IssueAutoGrant(repoId = liveContext.repoId, accountHash = liveContext.accountHash, isPublic = liveContext.isPublic, boardId = promised)
    // Not when the thread was settled meanwhile, also when it is open again, and not when the user took a permission back.
    store.note(threadId) { now ->
      if (now.archivedAt != null || now.state == j3.threads.ThreadState.SETTLED || now.questionsEndedAt != thread.questionsEndedAt || now.issueAutoGrant != freshThread.issueAutoGrant) now
      else now.copy(issueAutoGrant = grant)
    }
  }
  ended
}
