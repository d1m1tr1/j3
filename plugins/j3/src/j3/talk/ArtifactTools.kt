package j3.talk

import j3.artifacts.ArtifactKind
import j3.artifacts.ArtifactRow
import j3.artifacts.artifactFacts
import j3.artifacts.artifactPages
import j3.artifacts.artifactsOf
import j3.artifacts.picturesOf
import j3.checkpoints.jdkFileSystem
import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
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
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Semaphore

internal const val TOOL_LIST_ARTIFACTS = "list_artifacts"
internal const val TOOL_READ_ARTIFACT = "read_artifact"
internal const val TOOL_SHOW_ARTIFACT = "show_artifact"
internal const val TOOL_SHOW_FILE = "show_file"
internal const val TOOL_COMPARE_PREVIEWS = "compare_previews"
internal val artifactToolNames = setOf(TOOL_LIST_ARTIFACTS, TOOL_READ_ARTIFACT, TOOL_SHOW_ARTIFACT, TOOL_SHOW_FILE, TOOL_COMPARE_PREVIEWS)
internal const val ARTIFACT_UNAVAILABLE = "This artifact is unavailable or changed. Call list_artifacts again."
internal const val MAX_SHOW_FILE_PER_TURN = 10
internal const val SHOW_FILE_TITLE_MAX = 120
private const val PAGE_COUNT = 10
private val SHOW_PICTURE_EXT = Regex("\\.(?:png|jpe?g|gif|webp|svg)$", RegexOption.IGNORE_CASE)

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
  val facts = artifactFacts(thread.id, thread.title, items, emptyList(), null, null, { false }, 0L, thread.workDir, thread.turnArtifacts)
  val picsByPath = LinkedHashMap<String, j3.artifacts.FileFacts>()
  for (pic in facts.pictures + picturesOf(items, thread.workDir)) {
    val prev = picsByPath[pic.path]
    if (prev == null || pic.turn > prev.turn) picsByPath[pic.path] = pic
    else if (pic.turn == prev.turn) picsByPath[pic.path] = prev.copy(
      title = prev.title.ifBlank { pic.title },
      subagent = prev.subagent || pic.subagent,
      changedDuringTurn = prev.changedDuringTurn || pic.changedDuringTurn,
    )
  }
  val allFacts = facts.copy(pictures = picsByPath.values.toList(), pages = artifactPages(items, hosts).pages)
  val rows = artifactsOf(listOf(allFacts)).filter { it.path != null || it.link != null }.sortedByDescending { it.turn }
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
      var omitted = 0
      putJsonArray("artifacts") {
        for (row in catalog.rows.subList(offset, end)) {
          val link = row.link
          val local = if (link == null) catalog.local(row) ?: run { omitted++; continue } else null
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
      if (omitted > 0) put("omitted", omitted)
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

private fun fileKindOf(path: String): String? = when {
  isHtmlPath(path) -> "page"
  isMarkdownPath(path) -> "document"
  SHOW_PICTURE_EXT.containsMatchIn(path) -> "picture"
  else -> null
}

private fun currentTurnNotices(items: List<TranscriptItem>): List<TranscriptItem.Notice> {
  val start = items.indexOfLast { j3.ui.chat.startsTurn(it) }
  val slice = if (start >= 0) items.subList(start, items.size) else items
  return slice.filterIsInstance<TranscriptItem.Notice>().filter { it.shownPath != null && it.shownStamp != null }
}

private fun hasSymlinkAlong(root: Path, relative: Path): Boolean {
  var current = root
  if (Files.isSymbolicLink(current)) return true
  for (part in relative) {
    current = current.resolve(part)
    if (Files.isSymbolicLink(current)) return true
  }
  return false
}

/** Offer a project file (HTML, Markdown, or picture) inside the thread's folder pinned to its exact version. */
internal fun showFileCall(
  store: ThreadStore, thread: J3Thread, args: JsonObject, mask: (String) -> String,
  browserOn: () -> Boolean, valid: () -> Boolean,
): JsonObject {
  fun denied() = toolResult(ARTIFACT_UNAVAILABLE, true)
  if (!valid()) return denied()
  if (args.keys.any { it != "path" && it != "title" }) {
    return toolResult("Supply a relative path and an optional title.", true)
  }
  val rawPath = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: return toolResult("Supply a path inside this thread's folder.", true)
  if (rawPath.isBlank() || rawPath.length > 1024 || '\\' in rawPath || rawPath.any { it.isISOControl() }) {
    return toolResult("Supply a path inside this thread's folder.", true)
  }
  val rawTitle = if ("title" in args) {
    (args["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= SHOW_FILE_TITLE_MAX }
      ?: return toolResult("Supply a title of at most $SHOW_FILE_TITLE_MAX characters.", true)
  }
  else null
  val root = try { jdkFileSystem().getPath(thread.workDir).normalize() } catch (_: InvalidPathException) { return denied() }
  if (!root.isAbsolute || thread.archivedAt != null) return denied()
  val candidate = try { jdkFileSystem().getPath(rawPath) } catch (_: InvalidPathException) {
    return toolResult("Supply a path inside this thread's folder.", true)
  }
  if (candidate.isAbsolute || candidate.any { it.toString() == ".." }) {
    return toolResult("Supply a path inside this thread's folder.", true)
  }
  val file = root.resolve(candidate).normalize()
  if (file == root || !file.startsWith(root)) {
    return toolResult("Supply a path inside this thread's folder.", true)
  }
  val relative = root.relativize(file)
  val relativeText = relative.joinToString("/")
  if (safeLine(maskSecrets(maskBearer(withoutSecrets(mask(relativeText), emptyList())))) != relativeText) {
    return toolResult("Take out what looks like a secret from the file path.", true)
  }
  if (hasSymlinkAlong(root, relative)) {
    return toolResult("Links cannot be shown. Supply a plain file inside this thread's folder.", true)
  }
  if (!Files.exists(file, NOFOLLOW_LINKS)) {
    return toolResult("The file does not exist.", true)
  }
  if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) {
    return toolResult("Supply a plain file inside this thread's folder.", true)
  }
  val kind = fileKindOf(relativeText)
    ?: return toolResult("Only HTML, Markdown and picture files can be shown.", true)
  val stamp = artifactStamp(root, file)
    ?: return toolResult("This file is unavailable or changed. Try again.", true)
  val maxBytes = if (kind == "picture") MAX_PICTURE.toLong() else MAX_TEXT.toLong()
  if (stamp.size > maxBytes) {
    return toolResult("This file is too large to show.", true)
  }
  val stableId = "file-" + key("$root\u0000$relativeText\u0000${stamp.revision}")
  val opensAsText = kind == "page" && !browserOn()
  val title = safeLine(maskBearer(withoutSecrets(mask(rawTitle ?: file.fileName.toString()), emptyList())))
  val lock = showFileLocks.computeIfAbsent(thread.id) { Any() }
  synchronized(lock) {
    val items = visibleItems(store.peekTranscriptOrNull(thread.id) ?: return denied())
    val offered = currentTurnNotices(items)
    // Deduplicate the same version of a file offered again in the same turn.
    offered.firstOrNull { it.shownPath == relativeText && it.shownStamp == stamp.revision }?.let { existing ->
      if (!valid()) return denied()
      return toolResult(buildJsonObject {
        put("id", existing.artifactId ?: stableId)
        put("path", safeLine(mask(relativeText)))
        put("kind", kind)
        if (opensAsText) put("opens_as", "text")
        put("message", "Offered the file in chat. The user can open it.")
      }.toString(), false)
    }
    if (offered.size >= MAX_SHOW_FILE_PER_TURN) {
      return toolResult("You can show at most $MAX_SHOW_FILE_PER_TURN files in one turn.", true)
    }
    if (!valid() || artifactStamp(root, file) != stamp) return denied()
    try {
      showFileNotice(store, thread.id, stableId, title, relativeText, stamp.revision, kind)
    }
    catch (_: java.io.IOException) {
      return denied()
    }
  }
  return toolResult(buildJsonObject {
    put("id", stableId)
    put("path", safeLine(mask(relativeText)))
    put("kind", kind)
    if (opensAsText) put("opens_as", "text")
    put("message", "Offered the file in chat. The user can open it.")
  }.toString(), false)
}

private val showFileLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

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
