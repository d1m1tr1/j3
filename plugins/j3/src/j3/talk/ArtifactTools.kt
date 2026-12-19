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
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Semaphore

internal const val TOOL_LIST_ARTIFACTS = "list_artifacts"
internal const val TOOL_READ_ARTIFACT = "read_artifact"
internal const val TOOL_SHOW_ARTIFACT = "show_artifact"
internal const val TOOL_COMPARE_PREVIEWS = "compare_previews"
internal val artifactToolNames = setOf(TOOL_LIST_ARTIFACTS, TOOL_READ_ARTIFACT, TOOL_SHOW_ARTIFACT, TOOL_COMPARE_PREVIEWS)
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
  if (name == TOOL_COMPARE_PREVIEWS) return catalog.compare(args, ::current)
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

private val comparisonSlot = Semaphore(1)
private val comparisonFields = setOf("before_id", "after_id", "before_theme", "after_theme", "before_scale", "after_scale")

private fun Catalog.compare(args: JsonObject, current: () -> Boolean): JsonObject {
  fun invalid() = toolResult("Use two picture IDs. Supply themes (light or dark) and scales (0.1 to 10) in pairs.", true)
  fun denied() = toolResult(ARTIFACT_UNAVAILABLE, true)
  fun string(field: String) = (args[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
  fun scale(field: String) = (args[field] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it in 0.1..10.0 }
  if (args.keys.any { it !in comparisonFields }) return invalid()
  val mismatches = mutableListOf<String>()
  val unverified = mutableListOf<String>()
  val themes = setOf("light", "dark")
  if ("before_theme" in args || "after_theme" in args) {
    val before = string("before_theme")?.takeIf { it in themes } ?: return invalid()
    val after = string("after_theme")?.takeIf { it in themes } ?: return invalid()
    if (before != after) mismatches.add("theme")
  }
  else unverified.add("theme")
  if ("before_scale" in args || "after_scale" in args) {
    val before = scale("before_scale") ?: return invalid()
    val after = scale("after_scale") ?: return invalid()
    if (before != after) mismatches.add("scale")
  }
  else unverified.add("scale")
  val before = find(string("before_id") ?: return invalid())?.takeIf { it.row.kind == ArtifactKind.PICTURE } ?: return denied()
  val after = find(string("after_id") ?: return invalid())?.takeIf { it.row.kind == ArtifactKind.PICTURE } ?: return denied()
  if (!comparisonSlot.tryAcquire()) return toolResult("Another comparison is in progress. Try again shortly.", true)
  try {
    if (!current()) return denied()
    val result = withArtifactBytes(root, before.file, before.stamp, picture = true) { left ->
      if (!current()) denied()
      else withArtifactBytes(root, after.file, after.stamp, picture = true) { right ->
        comparePictures(left, right, mismatches, unverified, current)
      }
    }
    return if (current()) result else denied()
  }
  finally {
    comparisonSlot.release()
  }
}
