package j3.review

import j3.J3Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * The review comments waiting to be sent, per thread, in `<root>/<threadId>/comments.json`. They are kept on disk
 * because a review often spans a restart: comments are collected across several files and sent in one message.
 */
class ReviewComments(private val root: Path = J3Paths.threads()) {
  private val serializer = ListSerializer(ReviewComment.serializer())
  private val _revision = MutableStateFlow(0L)

  /** Goes up by one on every change to any thread's comments. */
  val revision: StateFlow<Long> = _revision

  @Synchronized
  fun list(threadId: String): List<ReviewComment> {
    val file = file(threadId)
    if (!file.exists()) return emptyList()
    return try {
      Json.decodeFromString(serializer, file.readText())
    }
    catch (_: Exception) {
      emptyList()
    }
  }

  @Synchronized
  fun add(threadId: String, path: String, startLine: Int, endLine: Int, quote: String, text: String): ReviewComment {
    val comment = ReviewComment(UUID.randomUUID().toString(), path, startLine, endLine, quote.take(MAX_QUOTE), text)
    write(threadId, list(threadId) + comment)
    return comment
  }

  @Synchronized
  fun remove(threadId: String, id: String) = clear(threadId, listOf(id))

  @Synchronized
  fun clear(threadId: String, ids: Collection<String>) {
    val gone = ids.toSet()
    val current = list(threadId)
    val kept = current.filter { it.id !in gone }
    // Most messages carry no comments; nothing to write then, and no folder to create for a thread that has none.
    if (kept.size != current.size) write(threadId, kept)
  }

  private fun file(threadId: String): Path = root.resolve(threadId).resolve("comments.json")

  private fun write(threadId: String, comments: List<ReviewComment>) {
    val file = file(threadId)
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling("comments.json.tmp")
    Files.writeString(temp, Json.encodeToString(serializer, comments))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    _revision.update { it + 1 }
  }

  private companion object {
    const val MAX_QUOTE = 400
  }
}
