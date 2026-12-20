package j3.talk

import j3.changes.ChangesReader
import j3.changes.firstBytes
import j3.changes.namesOf
import j3.changes.readInside
import j3.checkpoints.Checkpoint
import j3.checkpoints.Checkpoints
import j3.checkpoints.SnapshotText
import j3.checkpoints.jdkFileSystem
import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.ui.chat.startsTurn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal const val TOOL_TURN_DIFF = "turn_diff"
private const val MAX_BYTES = 1_000_000
private const val FILE_PAGE = 20
private val fields = setOf("turn", "path", "cursor", "expected_revision")

private fun digest(parts: List<String>): String {
  val hash = MessageDigest.getInstance("SHA-256")
  for (part in parts) {
    hash.update(part.toByteArray())
    hash.update(0)
  }
  return HexFormat.of().formatHex(hash.digest())
}

private data class Interval(val before: Checkpoint, val after: Checkpoint?)

/** Compare only adjacent visible turns. A missing checkpoint or a rewind breaks the interval. */
private fun interval(items: List<TranscriptItem>, turn: Int, saved: List<Checkpoint>): Interval? {
  val shown = visibleItems(items)
  val starts = shown.indices.filter { startsTurn(shown[it]) }
  val from = starts.getOrNull(turn - 1) ?: return null
  val to = starts.getOrNull(turn)
  if (shown.subList(from, to ?: shown.size).any { it is TranscriptItem.Cut }) return null
  fun at(index: Int): Checkpoint? {
    val number = (shown[index] as? TranscriptItem.UserMessage)?.checkpoint ?: return null
    return saved.singleOrNull { it.index == number }
  }
  val before = at(from) ?: return null
  val after = if (to == null) null else at(to) ?: return null
  return Interval(before, after)
}

private fun diskRevision(root: Path, path: String): String? {
  var file = root
  for (part in path.split('/')) {
    file = file.resolve(part)
    if (Files.isSymbolicLink(file)) return null
    if (Files.notExists(file, NOFOLLOW_LINKS)) return "missing"
  }
  return artifactStamp(root, file)?.revision
}

private fun liveText(root: Path, path: String, stamp: String): SnapshotText {
  if (stamp == "missing") return SnapshotText.Missing
  return try {
    val bytes = readInside(root, path, timeoutMs = 5000, strict = true, rootIsReal = true) { firstBytes(it, MAX_BYTES + 1) }
    if (bytes.size > MAX_BYTES) SnapshotText.Unreadable else SnapshotText.Text(bytes.decodeToString(throwOnInvalidSequence = true))
  }
  catch (_: IOException) {
    SnapshotText.Unreadable
  }
}

private fun SnapshotText.body(): String? = when (this) {
  SnapshotText.Missing -> ""
  SnapshotText.Unreadable -> null
  is SnapshotText.Text -> text
}

internal fun turnDiff(
  thread: J3Thread, items: List<TranscriptItem>, args: JsonObject, mask: (String) -> String,
): JsonObject {
  fun invalid() = toolResult("Supply a visible turn number, a listed relative path and its cursor if needed.", true)
  fun unavailable() = toolResult("The turn has no complete checkpoint comparison. Check the turn and its snapshots.", true)
  fun stale() = toolResult("The comparison changed or the cursor is stale. Read the turn again.", true)
  fun unreadable() = toolResult("Cannot safely compare this file. Check its type, size and path.", true)
  fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val turn = (args["turn"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return invalid()
  if (turn < 1 || args.keys.any { it !in fields || it != "turn" && string(it).isNullOrEmpty() }) return invalid()
  val path = string("path")
  val cursor = string("cursor")
  val expected = string("expected_revision")
  fun safe(path: String) = path.length in 1..1024 && path.none { it.isISOControl() || it == '\\' || it == ':' } &&
    namesOf(path)?.none { it.equals(".git", true) } == true && safeLine(maskSecrets(withoutSecrets(mask(path), emptyList()))) == path
  if (path != null && !safe(path)) return invalid()
  val root = jdkFileSystem().getPath(thread.workDir)
  if (!root.isAbsolute || root != root.normalize() || !Files.isDirectory(root, NOFOLLOW_LINKS)) return unavailable()
  val snapshots = Checkpoints(thread.id, root)
  val range = interval(items, turn, snapshots.list()) ?: return unavailable()
  val base = range.before
  val after = range.after
  val live = if (after == null) ChangesReader().readThisTurn(thread.workDir, thread.id, base.index) else null
  if (live != null && (live.problem != null || live.base != base.commit)) return unavailable()
  val paths = if (after == null) live!!.files.map { it.path }.sorted()
              else historicalPaths(thread.workDir, base, after) ?: return unavailable()
  val scope = listOf(thread.id, thread.workDir, turn.toString(), base.commit, after?.commit ?: "working-tree")
  if (path != null && path !in paths) return if (expected != null || cursor != null) stale() else invalid()
  val stamp = if (path == null) null else diskRevision(root, path) ?: return unreadable()
  val revision = if (path == null) digest(scope + "list" + paths) else digest(scope + listOf("file", path, stamp!!))
  if (expected != null && expected != revision) return stale()
  val offset = if (cursor == null) 0 else {
    if (cursor.substringBefore(':') != revision) return stale()
    cursor.substringAfter(':').toIntOrNull()?.takeIf { it > 0 } ?: return invalid()
  }
  val page = if (path == null) {
    if (offset > 0 && offset >= paths.size) return invalid()
    val end = minOf(paths.size, offset + FILE_PAGE)
    buildJsonObject {
      putJsonArray("files") {
        for (file in paths.subList(offset, end)) {
          if (safe(file)) addJsonObject { put("path", file) }
        }
      }
      put("partial", paths.subList(offset, end).any { !safe(it) } || live != null && (live.notListed > 0 || live.unnamed > 0))
      if (end < paths.size) put("nextCursor", "$revision:$end")
    }
  }
  else {
    val left = snapshots.text(base, path)
    val right = if (after == null) liveText(root, path, stamp!!) else snapshots.text(after, path)
    val hunks = turnHunks(left.body() ?: return unreadable(), right.body() ?: return unreadable(), offset, mask) ?: return unreadable()
    if (diskRevision(root, path) != stamp) return stale()
    buildJsonObject {
      put("path", path)
      put("fileRevision", stamp)
      put("kind", when {
        left == SnapshotText.Missing -> "added"
        right == SnapshotText.Missing -> "deleted"
        else -> "modified"
      })
      put("hunks", hunks.getValue("hunks"))
      put("redacted", hunks.getValue("redacted"))
      hunks["nextOffset"]?.let { put("nextCursor", "$revision:$it") }
    }
  }
  if (interval(items, turn, snapshots.list()) != range) return stale()
  return toolResult(buildJsonObject {
    put("turn", turn)
    put("attribution", "shared")
    put("baseRevision", base.commit)
    put("currentRevision", after?.commit ?: stamp ?: revision)
    put("source", if (after == null) "working-tree" else "next-checkpoint")
    put("revision", revision)
    for ((key, value) in page) put(key, value)
  }.toString(), false)
}
