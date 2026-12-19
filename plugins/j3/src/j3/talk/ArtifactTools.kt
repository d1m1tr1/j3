package j3.talk

import j3.artifacts.ArtifactKind
import j3.artifacts.ArtifactRow
import j3.artifacts.artifactFacts
import j3.artifacts.artifactPages
import j3.artifacts.artifactsOf
import j3.artifacts.picturesOf
import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.isHtmlPath
import j3.threads.isMarkdownPath
import j3.threads.visibleItems
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64

internal const val TOOL_LIST_ARTIFACTS = "list_artifacts"
internal const val TOOL_READ_ARTIFACT = "read_artifact"
internal const val TOOL_SHOW_ARTIFACT = "show_artifact"
internal val artifactToolNames = setOf(TOOL_LIST_ARTIFACTS, TOOL_READ_ARTIFACT, TOOL_SHOW_ARTIFACT)
internal const val ARTIFACT_UNAVAILABLE = "This artifact is unavailable or changed. Call list_artifacts again."
private const val PAGE_COUNT = 10

private fun key(value: String): String = Base64.getUrlEncoder().withoutPadding()
  .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).copyOf(16))

private data class LocalArtifact(val file: Path, val stamp: ArtifactStamp, val row: ArtifactRow, val id: String)

/** Resolve IDs from the visible transcript. No caller supplies a path. */
private class Catalog(val root: Path, val rows: List<ArtifactRow>) {
  private fun prefix(row: ArtifactRow): String = key("$root\u0000${row.id}\u0000${row.turn}")

  fun local(row: ArtifactRow): LocalArtifact? {
    val path = row.path ?: return null
    if (row.kind != ArtifactKind.PICTURE && !isMarkdownPath(path) && !isHtmlPath(path)) return null
    val file = try { root.resolve(path) } catch (_: InvalidPathException) { return null }
    if (file != file.normalize() || file == root || !file.startsWith(root)) return null
    val stamp = artifactStamp(root, file) ?: return null
    return LocalArtifact(file, stamp, row, prefix(row) + "." + key(stamp.revision))
  }

  fun find(id: String): LocalArtifact? {
    if (id.length != 45) return null
    val first = id.substringBefore('.')
    val row = rows.firstOrNull { prefix(it) == first } ?: return null
    return local(row)?.takeIf { it.id == id }
  }
}

private fun catalog(store: ThreadStore, thread: J3Thread, hosts: List<String>): Catalog? {
  val root = try { j3.checkpoints.jdkFileSystem().getPath(thread.workDir).normalize() } catch (_: InvalidPathException) { return null }
  if (!root.isAbsolute || thread.archivedAt != null) return null
  val items = visibleItems(store.peekTranscriptOrNull(thread.id) ?: return null)
  val facts = artifactFacts(thread.id, thread.title, items, emptyList(), null, null, { false }, 0L, thread.workDir)
    .copy(pictures = picturesOf(items, thread.workDir), pages = artifactPages(items, hosts).pages)
  val rows = artifactsOf(listOf(facts)).filter { it.path != null || it.link != null }.sortedByDescending { it.turn }
  return Catalog(root, rows)
}

internal fun resolveShownArtifact(store: ThreadStore, threadId: String, id: String): Path? {
  val thread = store.get(threadId) ?: return null
  return catalog(store, thread, emptyList())?.find(id)?.file
}

private fun JsonObject.number(field: String, default: Int): Int? =
  if (field !in this) default else (get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

internal fun artifactCall(
  store: ThreadStore, thread: J3Thread, name: String, args: JsonObject, hosts: List<String>,
  mask: (String) -> String, valid: () -> Boolean,
): JsonObject {
  fun denied() = toolResult(ARTIFACT_UNAVAILABLE, true)
  fun invalid() = toolResult("Invalid artifact arguments. Use an ID from list_artifacts and a valid range.", true)
  fun title(row: ArtifactRow) = safeLine(maskBearer(withoutSecrets(mask(row.title), emptyList())))
  val offset = args.number("offset", 0)?.takeIf { it >= 0 } ?: return invalid()
  val limit = args.number("limit", 4096)?.takeIf { it in 1..16384 } ?: return invalid()
  val revision = store.transcriptRevision(thread.id)
  fun current() = valid() && store.transcriptRevision(thread.id) == revision
  val catalog = catalog(store, thread, hosts) ?: return denied()
  if (name == TOOL_LIST_ARTIFACTS) {
    if (args.keys.any { it != "offset" } || offset > catalog.rows.size) return invalid()
    val end = minOf(offset + PAGE_COUNT, catalog.rows.size)
    val result = buildJsonObject {
      putJsonArray("artifacts") {
        for (row in catalog.rows.subList(offset, end)) {
          val link = row.link
          val local = if (link == null) catalog.local(row) ?: continue else null
          addJsonObject {
            put("type", row.kind.name.lowercase())
            put("title", title(row))
            put("turn", row.turn)
            if (local != null) {
              put("id", local.id)
              put("size", local.stamp.size)
              put("file", safeLine(mask(local.file.fileName.toString())))
            }
            else put("url", mask(link!!))
          }
        }
      }
      if (end < catalog.rows.size) put("nextOffset", end)
    }
    return if (current()) toolResult(result.toString(), false) else denied()
  }
  val id = (args["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return invalid()
  val local = catalog.find(id) ?: return denied()
  return when (name) {
    TOOL_READ_ARTIFACT -> {
      if (args.keys.any { it !in setOf("id", "offset", "limit") }) return invalid()
      val result = artifactPreview(catalog.root, local.file, local.stamp, local.row.kind == ArtifactKind.PICTURE, offset, limit, mask)
      if (current()) result else denied()
    }
    TOOL_SHOW_ARTIFACT -> {
      if (args.size != 1) return invalid()
      if (!current()) return denied()
      try { showArtifact(store, thread.id, id, title(local.row)) } catch (_: java.io.IOException) { return denied() }
      toolResult("Offered the file in chat. The user can open it.", false)
    }
    else -> invalid()
  }
}
