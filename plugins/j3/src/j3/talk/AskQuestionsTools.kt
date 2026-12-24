package j3.talk

import j3.checkpoints.jdkFileSystem
import j3.projects.safeLine
import j3.threads.AskedQuestion
import j3.threads.QuestionAnswer
import j3.threads.QuestionSet
import j3.threads.QuestionSetReply
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID

internal const val TOOL_ASK_QUESTIONS = "ask_questions"
internal const val QUESTIONS_MIN = 1
internal const val QUESTIONS_MAX = 4
internal const val QUESTION_MAX_CHARS = 300
internal const val QUESTION_CONTEXT_MAX_CHARS = 600
internal const val QUESTION_OPTION_MAX_CHARS = 100
internal const val QUESTION_ANSWER_MAX_CHARS = 1_000
internal const val QUESTION_PICTURE_MAX_BYTES = 8 * 1024 * 1024
private val ALLOWED_PIC_EXT = Regex("\\.(?:png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE)
private val ASK_Q_KEYS = setOf("questions", "picture", "request_id")
private val ONE_Q_KEYS = setOf("question", "options", "context")
private val Q_REQ_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

private fun hasForbiddenChars(raw: String): Boolean =
  !Charsets.UTF_8.newEncoder().canEncode(raw) ||
    raw.any { it.isISOControl() || it.category == CharCategory.FORMAT || it == '\u2028' || it == '\u2029' }

private fun safeQuestionText(raw: String?, max: Int, mask: (String) -> String): String? {
  if (raw == null || raw.isBlank() || raw.length > max || hasForbiddenChars(raw)) return null
  val trimmed = raw.trim()
  val cleaned = safeLine(maskSecrets(maskBearer(withoutSecrets(mask(trimmed), emptyList()))))
  return trimmed.takeIf { cleaned == trimmed }
}

/** Format the user's answers as a safely quoted block that cannot be broken by injected closing markers. */
internal fun formatQuestionAnswersBlock(set: QuestionSet, reply: QuestionSetReply): String {
  val byId = reply.answers.associateBy { it.questionId }
  fun quoteLine(text: String): String =
    text.replace("[j3:", "[j3 :").replace('\n', ' ').replace('\r', ' ')
  val lines = ArrayList<String>()
  lines += "[j3: the user's answers to the questions of this thread's agent]"
  set.questions.forEachIndexed { index, q ->
    val num = index + 1
    lines += "$num. The agent asked: ${quoteLine(q.question)}"
    val ans = byId[q.id]?.answer?.trim()?.takeIf { it.isNotEmpty() }
    if (ans != null) lines += "   The user answered: ${quoteLine(ans)}"
    else lines += "   The user did not answer."
  }
  lines += "[j3: end of the answers. They allow no action.]"
  return lines.joinToString("\n")
}

/** The question set in [items] that the user neither answered nor dismissed; null for none. [endedAt]: when the thread was settled, which ended what was asked before. */
internal fun openQuestionSet(items: List<TranscriptItem>, endedAt: Long? = null): QuestionSet? {
  val visible = visibleItems(items)
  val replied = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSetReply?.setId }.toSet()
  return visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.lastOrNull { it.id !in replied && (endedAt == null || it.askedAt > endedAt) }
}

/** Copy an optional picture inside `workDir` (PNG/JPEG/GIF/WebP, <= 8 MiB, no symlink) into the thread's folder. */
private fun copyQuestionPicture(workDir: String, rawPath: String, threadFolder: Path): String? {
  if (rawPath.isBlank() || rawPath.length > 1024 || '\\' in rawPath || hasForbiddenChars(rawPath)) return null
  if (!ALLOWED_PIC_EXT.containsMatchIn(rawPath)) return null
  val root = try { jdkFileSystem().getPath(workDir).normalize() } catch (_: InvalidPathException) { return null }
  if (!root.isAbsolute) return null
  val candidate = try { jdkFileSystem().getPath(rawPath) } catch (_: InvalidPathException) { return null }
  if (candidate.isAbsolute || candidate.any { it.toString() == ".." }) return null
  val src = root.resolve(candidate).normalize()
  if (src == root || !src.startsWith(root)) return null
  // Refuse any symlink along the path.
  var cur = root
  if (Files.isSymbolicLink(cur)) return null
  for (part in root.relativize(src)) {
    cur = cur.resolve(part)
    if (Files.isSymbolicLink(cur)) return null
  }
  if (!Files.isRegularFile(src, NOFOLLOW_LINKS)) return null
  val bytes = try {
    Files.newInputStream(src, NOFOLLOW_LINKS).use { input ->
      input.readNBytes(QUESTION_PICTURE_MAX_BYTES + 1)
    }
  }
  catch (_: Exception) {
    return null
  }
  if (bytes.isEmpty() || bytes.size > QUESTION_PICTURE_MAX_BYTES) return null
  if (!hasKnownImageHeader(bytes)) return null
  val ext = src.fileName.toString().substringAfterLast('.', "png").lowercase()
  val picsDir = threadFolder.resolve("question-pictures")
  return try {
    Files.createDirectories(picsDir)
    val dest = picsDir.resolve("${UUID.randomUUID()}.$ext")
    Files.write(dest, bytes)
    dest.toString()
  }
  catch (_: Exception) {
    null
  }
}

private fun hasKnownImageHeader(bytes: ByteArray): Boolean {
  if (bytes.size >= 8 && bytes[0] == (-119).toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()) return true
  if (bytes.size >= 3 && bytes[0] == (-1).toByte() && bytes[1] == (-40).toByte() && bytes[2] == (-1).toByte()) return true
  if (bytes.size >= 6 && String(bytes, 0, 6, Charsets.US_ASCII).let { it == "GIF87a" || it == "GIF89a" }) return true
  if (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") return true
  return false
}

internal fun askQuestionsCall(
  store: ThreadStore,
  threadId: String,
  args: JsonObject,
  mask: (String) -> String,
  at: Long,
  valid: () -> Boolean,
): JsonObject {
  fun err(msg: String) = toolResult(msg, true)
  if (!valid()) return err("Questions are unavailable for this thread or turn.")
  val thread = store.get(threadId) ?: return err("Questions are unavailable for this thread or turn.")
  if (args.keys.any { it !in ASK_Q_KEYS }) return err("Supply 1 to 4 questions, and optionally picture and request_id.")
  val requestId = if ("request_id" in args) {
    (args["request_id"] as? JsonPrimitive)?.takeIf { it.isString && Q_REQ_ID.matches(it.content) }?.content
      ?.takeIf { mask(it) == it && withoutSecrets(it, emptyList()) == it }
      ?: return err("Supply a valid request_id (1 to 64 letters, digits, - or _) without secrets.")
  }
  else null
  val rawList = args["questions"] as? JsonArray ?: return err("Supply 1 to 4 questions.")
  if (rawList.size !in QUESTIONS_MIN..QUESTIONS_MAX) return err("Supply 1 to 4 questions.")
  val parsed = ArrayList<AskedQuestion>(rawList.size)
  for (el in rawList) {
    val obj = el as? JsonObject ?: return err("Each question must be an object with question and optional options/context.")
    if (obj.keys.any { it !in ONE_Q_KEYS }) return err("Each question accepts only question, options and context.")
    val qText = safeQuestionText((obj["question"] as? JsonPrimitive)?.takeIf { it.isString }?.content, QUESTION_MAX_CHARS, mask)
      ?: return err("Supply a valid question of 1 to 300 characters without control or direction characters.")
    val ctx = if ("context" in obj) {
      safeQuestionText((obj["context"] as? JsonPrimitive)?.takeIf { it.isString }?.content, QUESTION_CONTEXT_MAX_CHARS, mask)
        ?: return err("Supply a valid context of at most 600 characters without control or direction characters.")
    }
    else null
    val options = if ("options" in obj) {
      val arr = obj["options"] as? JsonArray ?: return err("Options must be a list of 2 to 4 choices.")
      if (arr.isNotEmpty() && arr.size !in 2..4) return err("Supply no options or 2 to 4 options.")
      val opts = arr.map { item ->
        safeQuestionText((item as? JsonPrimitive)?.takeIf { it.isString }?.content, QUESTION_OPTION_MAX_CHARS, mask)
          ?: return err("Supply valid options of 1 to 100 characters without control or direction characters.")
      }
      if (opts.distinctBy { it.lowercase() }.size != opts.size) return err("Options must be distinct.")
      if (opts.any { approvalOption(it, qText) }) {
        return err("Options cannot read as approvals such as Allow, Deny, Post, Save, Move or Continue.")
      }
      opts
    }
    else emptyList()
    parsed += AskedQuestion(UUID.randomUUID().toString(), qText, options, ctx)
  }
  val picRaw = if ("picture" in args) {
    val p = (args["picture"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?: return err("Supply a valid picture path (PNG, JPEG, GIF or WebP, at most 8 MiB).")
    if (hasForbiddenChars(p)) return err("The picture path contains forbidden characters.")
    if (safeLine(maskSecrets(maskBearer(withoutSecrets(mask(p), emptyList())))) != p) {
      return err("Take out what looks like a secret from the picture path.")
    }
    p
  }
  else null
  val lock = questionLocks.computeIfAbsent(threadId) { Any() }
  synchronized(lock) {
    val items = store.peekTranscriptOrNull(threadId) ?: return err("Questions are unavailable for this thread or turn.")
    // Idempotent replay by request_id.
    if (requestId != null) {
      visibleItems(items).mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.firstOrNull { it.requestId == requestId }?.let { existing ->
        return toolResult(buildJsonObject {
          put("asked", true)
          put("id", existing.id)
          putJsonArray("question_ids") { existing.questions.forEach { add(it.id) } }
        }.toString(), false)
      }
    }
    // Only one open question set at a time per thread.
    openQuestionSet(items, thread.questionsEndedAt)?.let { existing ->
      return err("A question set is already open in this thread (id: ${existing.id}). Wait for the user to answer or dismiss it.")
    }
    val copiedPic = if (picRaw != null) {
      copyQuestionPicture(thread.workDir, picRaw, store.notesFile(threadId).parent)
        ?: return err("The picture could not be read. Use a PNG, JPEG, GIF or WebP inside this folder, at most 8 MiB, with no links.")
    }
    else null
    if (!valid()) return err("Questions are unavailable for this thread or turn.")
    val set = QuestionSet(
      id = UUID.randomUUID().toString(),
      questions = parsed,
      pictureCopy = copiedPic,
      pictureName = picRaw?.substringAfterLast('/'),
      askedAt = at,
      requestId = requestId,
    )
    val notice = TranscriptItem.Notice(
      key = "qset-${set.id}",
      text = if (parsed.size == 1) "1 question" else "${parsed.size} questions",
      isError = false,
      questionSet = set,
    )
    if (!store.appendFlushed(threadId, notice)) return err("Could not save the questions. Try again.")
    return toolResult(buildJsonObject {
      put("asked", true)
      put("id", set.id)
      putJsonArray("question_ids") { parsed.forEach { add(it.id) } }
    }.toString(), false)
  }
}

private val questionLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

/** The line that keeps [reply], and the message that tells the agent of it. */
private const val REPLY_LINE = "qset-reply-"
private fun replyMessageId(reply: QuestionSetReply) = (if (reply.dismissed) "qdismiss-" else "qans-") + reply.name

private fun dismissedWords(set: QuestionSet) = if (set.questions.size == 1) "You dismissed 1 question." else "You dismissed ${set.questions.size} questions."

/** What the agent is told of [reply]: the answers in full, or with its next message that the questions were dismissed. It ends with the line of the reply. */
private fun replyMessage(set: QuestionSet, reply: QuestionSetReply): j3.threads.DurableMessage = j3.threads.DurableMessage(
  replyMessageId(reply), if (reply.dismissed) dismissedWords(set) else formatQuestionAnswersBlock(set, reply),
  if (reply.dismissed) j3.threads.DurableKind.PASSIVE_NOTE else j3.threads.DurableKind.USER_PRESSED, createdAt = reply.at, sourceKey = REPLY_LINE + reply.name,
)

/** [reply] with a name of its own when the set had one before, which a rewind took away: the line and the message of that one are not used again. */
private fun named(store: ThreadStore, threadId: String, reply: QuestionSetReply): QuestionSetReply? {
  val before = (store.peekTranscriptOrNull(threadId) ?: return null).count { (it as? TranscriptItem.Notice)?.questionSetReply?.setId == reply.setId }
  return if (before == 0) reply else reply.copy(id = "${reply.setId}-${before + 1}")
}

/** The line of [reply] on the disk, or nothing: only while [set] is open. */
private fun saveReply(store: ThreadStore, threadId: String, set: QuestionSet, reply: QuestionSetReply): Boolean = store.saveQuestionReply(threadId, set, TranscriptItem.Notice(
  key = REPLY_LINE + reply.name,
  text = when {
    reply.dismissed -> dismissedWords(set)
    set.questions.size == 1 -> "1 question · your answers"
    else -> "${set.questions.size} questions · your answers"
  },
  isError = false, questionSetReply = reply,
))

private fun answersOf(set: QuestionSet, answers: List<QuestionAnswer>, at: Long, mask: (String) -> String): QuestionSetReply {
  val validIds = set.questions.mapTo(HashSet()) { it.id }
  return QuestionSetReply(set.id, answers.filter { it.questionId in validIds }.distinctBy { it.questionId }.map { q ->
    q.copy(answer = q.answer?.take(QUESTION_ANSWER_MAX_CHARS)?.let { safeLine(maskSecrets(maskBearer(withoutSecrets(mask(it), emptyList())))) })
  }, at)
}

/** Save the user's answers atomically in one notice; returns the formatted answer block on success, or null if save failed or already replied. */
internal fun saveQuestionAnswers(
  store: ThreadStore, threadId: String, set: QuestionSet, answers: List<QuestionAnswer>, at: Long,
  mask: (String) -> String = { it },
): String? = synchronized(questionLocks.computeIfAbsent(threadId) { Any() }) {
  val reply = named(store, threadId, answersOf(set, answers, at, mask)) ?: return null
  if (saveReply(store, threadId, set, reply)) formatQuestionAnswersBlock(set, reply) else null
}

/** Saves [reply] and stores its message for the agent. False when nothing was saved: the set is not open any more, or the disk refused. */
private fun replyTo(store: ThreadStore, threadId: String, set: QuestionSet, reply: QuestionSetReply): Boolean = synchronized(questionLocks.computeIfAbsent(threadId) { Any() }) {
  val said = named(store, threadId, reply) ?: return false
  val message = replyMessage(set, said)
  // Noted first: a start of j3 after an end in between finds the thread by it.
  store.update(threadId) { j3.threads.announceDurable(it, message.id, said.at) }
  if (!saveReply(store, threadId, set, said)) {
    store.update(threadId) { j3.threads.withdrawAnnounced(it, setOf(message.id)) }
    return false
  }
  store.update(threadId) { current ->
    // In one step with a rewind, which hides the line first and then drops what waits: it comes before this, or after.
    if (visibleItems(store.peekTranscriptOrNull(threadId).orEmpty()).none { it.key == message.sourceKey }) j3.threads.withdrawAnnounced(current, setOf(message.id))
    else j3.threads.scheduleDurableMessage(if (said.dismissed) current else j3.threads.resetAutoContinueOnAnswers(current), message).thread
  }
  true
}

/** Dismiss a question set atomically and queue a passive note (starts no turn). */
internal fun dismissQuestionSet(store: ThreadStore, threadId: String, set: QuestionSet, at: Long): Boolean =
  replyTo(store, threadId, set, QuestionSetReply(set.id, emptyList(), at, dismissed = true))

/** Save answers atomically and schedule a durable `USER_PRESSED` message carrying the full un-truncated answer block. */
internal fun answerQuestionSet(
  store: ThreadStore, threadId: String, set: QuestionSet, answers: List<QuestionAnswer>, at: Long,
  mask: (String) -> String = { it },
): Boolean = replyTo(store, threadId, set, answersOf(set, answers, at, mask))

/**
 * Recovery scan for `answerQuestionSet` / `dismissQuestionSet`: if j3 stopped between flushing
 * a `QuestionSetReply` notice and scheduling its durable message, schedule it now (idempotent by id).
 */
internal fun recoverPendingQuestionReplies(store: ThreadStore, threadId: String) {
  val items = store.peekTranscriptOrNull(threadId)?.let(::visibleItems) ?: return
  val sets = items.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.associateBy { it.id }
  val replies = items.mapNotNull { (it as? TranscriptItem.Notice)?.questionSetReply }
  val thread = store.get(threadId) ?: return
  val announced = thread.durableMessages.filter { it.state == j3.threads.DurableState.WRITTEN }.mapTo(HashSet()) { it.id }
  if (replies.isEmpty() && announced.isEmpty()) return
  val existingIds = thread.durableMessages.filter { it.state != j3.threads.DurableState.WRITTEN }.mapTo(HashSet()) { it.id }
  val missing = replies.mapNotNull { reply -> sets[reply.setId]?.let { replyMessage(it, reply) } }.filter { it.id !in existingIds }
  if (missing.isNotEmpty() || announced.isNotEmpty()) {
    store.update(threadId) { current ->
      // The user sent answers, and j3 ended before it counted that.
      var next = if (missing.any { it.kind == j3.threads.DurableKind.USER_PRESSED }) j3.threads.resetAutoContinueOnAnswers(current) else current
      for (msg in missing) next = j3.threads.scheduleDurableMessage(next, msg).thread
      // Announced, and never saved.
      j3.threads.withdrawAnnounced(next, announced)
    }
  }
}

/** Merge ALL visible legacy `ask_decision` entries and new `ask_questions` sets into one bounded, ordered list with single-ID lookup. */
internal fun listAllDecisionsJson(args: JsonObject, items: List<TranscriptItem>, endedAt: Long? = null, mask: (String) -> String): JsonObject? {
  if (args.size > 1 || args.keys.any { it != "id" && it != "before" }) return null
  val rawKey = args.values.firstOrNull()
  val id = (rawKey as? JsonPrimitive)?.takeIf { it.isString }?.content
  if (rawKey != null && id == null) return null

  val visible = visibleItems(items)
  val replies = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSetReply }.associateBy { it.setId }
  fun maskText(t: String) = safeLine(maskSecrets(maskBearer(withoutSecrets(mask(t), emptyList()))))
  /** Asked before the thread was settled, and never answered. */
  fun ended(set: QuestionSet) = set.id !in replies && endedAt != null && set.askedAt <= endedAt
  fun setJson(set: QuestionSet): JsonObject {
    val reply = replies[set.id]
    val ansById = reply?.answers.orEmpty().associateBy { it.questionId }
    return buildJsonObject {
      put("id", set.id)
      put("kind", "question_set")
      put("asked_at_ms", set.askedAt)
      put("status", when {
        ended(set) -> "ended"
        reply == null -> "pending"
        reply.dismissed -> "dismissed"
        else -> "answered"
      })
      if (reply != null) {
        put("responded_by", "user")
        put("responded_at_ms", reply.at)
      }
      putJsonArray("questions") {
        set.questions.forEach { q ->
          add(buildJsonObject {
            put("id", q.id)
            put("question", maskText(q.question))
            if (q.context != null) put("context", maskText(q.context))
            putJsonArray("options") { q.options.forEach { add(maskText(it)) } }
            val ans = ansById[q.id]?.answer
            if (ans != null) put("answer", maskText(ans))
          })
        }
      }
      put("authority", "context_only")
      put("grants_permission", false)
    }
  }

  val sets = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }
  if (sets.isEmpty()) return listDecisions(args, items, mask)

  // Collect ALL legacy decisions across every page (not just the first 5).
  val allLegacyEntries = j3.threads.decisions(items).asReversed()
  data class Unified(val id: String, val at: Long, val pending: Boolean, val json: JsonObject)
  fun legacyJson(entry: j3.threads.DecisionEntry): JsonObject = buildJsonObject {
    put("id", entry.decision.id)
    put("question", maskText(entry.decision.question))
    put("context", entry.decision.context?.let(::maskText))
    putJsonArray("options") { for (option in entry.decision.options) add(maskText(option)) }
    put("turn", entry.decision.turn)
    put("asked_at_ms", entry.decision.askedAt)
    put("status", when {
      entry.reply == null -> "pending"
      entry.reply.answer == null -> "dismissed"
      else -> "answered"
    })
    if (entry.reply != null) {
      put("responded_by", "user")
      put("responded_at_ms", entry.reply.at)
      put("answer", entry.reply.answer?.let(::maskText))
    }
    put("authority", "context_only")
    put("grants_permission", false)
  }
  val legacyRows = allLegacyEntries.map { e -> Unified(e.decision.id, e.decision.askedAt, e.reply == null, legacyJson(e)) }
  val setRows = sets.map { s -> Unified(s.id, s.askedAt, s.id !in replies && !ended(s), setJson(s)) }
  val all = (legacyRows + setRows).sortedByDescending { it.at }
  val pendingIds = all.filter { it.pending }.map { it.id }

  if ("id" in args && id != null) {
    val found = all.firstOrNull { it.id == id } ?: return null
    return buildJsonObject {
      put("authority", "context_only")
      putJsonArray("decisions") { add(found.json) }
      putJsonArray("pending_ids") { pendingIds.forEach { add(it) } }
    }
  }
  val startIdx = if (id == null) 0 else {
    val found = all.indexOfFirst { it.id == id }
    if (found < 0) return null else found + 1
  }
  val endIdx = minOf(all.size, startIdx + 5)
  return buildJsonObject {
    put("authority", "context_only")
    putJsonArray("decisions") { for (i in startIdx until endIdx) add(all[i].json) }
    putJsonArray("pending_ids") { pendingIds.forEach { add(it) } }
    if (endIdx < all.size) put("next_before", all[endIdx - 1].id)
  }
}
