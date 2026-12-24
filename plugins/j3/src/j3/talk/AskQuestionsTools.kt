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

/** Find the currently open (unanswered, undismissed) question set in [items], if any. */
internal fun openQuestionSet(items: List<TranscriptItem>): QuestionSet? {
  val visible = visibleItems(items)
  val replied = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSetReply?.setId }.toSet()
  return visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.lastOrNull { it.id !in replied }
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
    openQuestionSet(items)?.let { existing ->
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

/** Save the user's answers atomically in one notice; returns the formatted answer block on success, or null if save failed or already replied. */
internal fun saveQuestionAnswers(
  store: ThreadStore, threadId: String, set: QuestionSet, answers: List<QuestionAnswer>, at: Long,
): String? {
  val lock = questionLocks.computeIfAbsent(threadId) { Any() }
  synchronized(lock) {
    val existing = store.peekTranscriptOrNull(threadId)?.let(::visibleItems) ?: return null
    if (existing.any { (it as? TranscriptItem.Notice)?.questionSetReply?.setId == set.id }) return null
    val validIds = set.questions.mapTo(HashSet()) { it.id }
    val sanitized = answers.filter { it.questionId in validIds }.distinctBy { it.questionId }
      .map { it.copy(answer = it.answer?.take(QUESTION_ANSWER_MAX_CHARS)) }
    val reply = QuestionSetReply(set.id, sanitized, at, dismissed = false)
    val notice = TranscriptItem.Notice(
      key = "qset-reply-${set.id}",
      text = if (set.questions.size == 1) "1 question · your answers" else "${set.questions.size} questions · your answers",
      isError = false,
      questionSetReply = reply,
    )
    if (!store.appendFlushed(threadId, notice)) return null
    return formatQuestionAnswersBlock(set, reply)
  }
}

/** Merge both legacy `ask_decision` entries and new `ask_questions` sets into `list_decisions` output. */
internal fun listAllDecisionsJson(args: JsonObject, items: List<TranscriptItem>, mask: (String) -> String): JsonObject? {
  val base = listDecisions(args, items, mask) ?: return null
  if ("id" in args) return base
  val visible = visibleItems(items)
  val replies = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSetReply }.associateBy { it.setId }
  val sets = visible.mapNotNull { (it as? TranscriptItem.Notice)?.questionSet }.asReversed()
  if (sets.isEmpty()) return base
  return buildJsonObject {
    for ((k, v) in base) put(k, v)
    putJsonArray("question_sets") {
      for (set in sets) {
        val reply = replies[set.id]
        add(buildJsonObject {
          put("id", set.id)
          put("status", when {
            reply == null -> "pending"
            reply.dismissed -> "dismissed"
            else -> "answered"
          })
          putJsonArray("questions") {
            set.questions.forEach { q ->
              add(buildJsonObject {
                put("id", q.id)
                put("question", safeLine(maskSecrets(mask(q.question))))
              })
            }
          }
          put("grants_permission", false)
        })
      }
    }
  }
}
