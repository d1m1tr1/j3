package j3.talk

import j3.projects.safeLine
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.continuedNotes
import j3.ui.threadLink
import j3.ui.threadOfLink
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private const val CHILDREN_MAX = 8
private const val NOTES_PREVIEW = 4_096
private const val ORIGIN_SUFFIX = "-continuation-origin"

/** The caller supplies only readable threads and the current thread's visible transcript. Never infer links from prose. */
internal fun threadContext(
  thread: J3Thread, notes: String?, related: List<J3Thread>, visible: List<TranscriptItem> = emptyList(),
  /** The secrets that j3 gave out in the thread: its title can hold a part of one. */
  secrets: Collection<String> = emptyList(),
): JsonObject = buildJsonObject {
  var clipped = false
  fun preview(value: String, max: Int): String {
    if (value.length > max) {
      clipped = true
      return "…"
    }
    return safeLine(maskSecrets(withoutSecrets(value, emptyList())))
  }

  fun exact(value: String, max: Int): String? {
    if (preview(value, max) == value) return value
    clipped = true
    return null
  }

  put("id", thread.id.takeIf { LISTED_ID.matches(it) })
  put("title", preview(j3.sessions.titleWithoutSecrets(thread.title, thread.firstPrompt, secrets), 256))
  put("projectPath", exact(thread.projectPath, 1_024))
  put("workDir", exact(thread.workDir, 1_024))
  put("branch", thread.branch?.let { exact(it, 256) })
  put("mode", thread.permissionMode.name.lowercase())
  put("state", thread.state.name.lowercase())

  val others = related.filter {
    it.projectPath == thread.projectPath && it.id != thread.id && threadOfLink(threadLink(it.id)) == it.id
  }
  fun link(name: String, id: String?) {
    if (id != null && others.any { it.id == id }) {
      put("${name}Id", id)
      put("${name}Link", threadLink(id))
    }
  }
  link("parent", thread.startedBy?.threadId)
  val origin = visible.firstNotNullOfOrNull { (it as? TranscriptItem.Notice)?.takeIf { item -> item.key.endsWith(ORIGIN_SUFFIX) } }
  val source = origin?.let { notice ->
    val key = notice.key.removeSuffix(ORIGIN_SUFFIX)
    (visible.firstOrNull { it.key == key } as? TranscriptItem.Notice)?.link ?: notice.link
  } ?: thread.continues
  link("source", source)
  link("original", origin?.link?.takeUnless { it == source })

  val children = others.filter { it.startedBy?.threadId == thread.id }.sortedByDescending { it.updatedAt }
  putJsonArray("children") {
    for (child in children.take(CHILDREN_MAX)) {
      add(buildJsonObject {
        put("id", child.id)
        put("state", child.state.name.lowercase())
        put("lastOutcome", child.outcome?.name?.lowercase())
      })
    }
  }
  put("childrenTruncated", children.size > CHILDREN_MAX)

  // A rewind can hide the turn that added a note. Notes have no turn numbers.
  val cut = visible.any { it is TranscriptItem.Cut }
  val active = if (notes == null || cut) null else continuedNotes(notes)?.removeSuffix("\n## Done\n")
  put("notesStatus", when {
    cut -> "rewound"
    notes == null -> "unavailable"
    active == null -> "empty"
    else -> "available"
  })
  put("notesAuthority", "context_only")
  // Masked whole before the cut: the end of a key block, or a token on the line after its word, has no shape of its own.
  put("notes", active?.let(::maskSecrets)?.let {
    val excerpt = if (it.length <= NOTES_PREVIEW) it else {
      clipped = true
      val half = NOTES_PREVIEW / 2
      it.take(half).substringBeforeLast('\n', "") + "\n…\n" + it.takeLast(half).substringAfter('\n', "")
    }
    excerpt.lineSequence().joinToString("\n") { line -> preview(line, 1_024) }
  })
  put("truncated", clipped || children.size > CHILDREN_MAX)
}
