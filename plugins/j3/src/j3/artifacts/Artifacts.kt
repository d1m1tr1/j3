package j3.artifacts

import j3.git.lineOf
import j3.threads.TranscriptItem
import java.net.URI

/*
 * Phase 11 §7b (board `ArtifactsMore`): pages and pictures join the Artifacts window. A page is a link an agent
 * wrote to a host the user allows (Settings › Artifacts); j3 fetches nothing, and opens it in the browser only on
 * the user's press. A picture is a file inside the thread's folder that the agent wrote or named; outside the
 * folder it is not listed. Nothing here reads a file or the network.
 */

/** The hosts whose links are pages, until the user says otherwise. */
val DEFAULT_PAGE_HOSTS: List<String> = listOf("claude.ai")

/** The most page links taken from one thread; the rest are counted ([moreLinks]). */
const val PAGE_LINKS_MAX = 50

/** A page link of a thread: its address, the words of its link when it had any, and the latest turn it was written in. */
data class PageFacts(val url: String, val title: String?, val turn: Int)

/** The pages of a thread, at most [PAGE_LINKS_MAX], and how many more links were left out: [moreAtLeast] when there were more than [more] still. */
data class PagesFound(val pages: List<PageFacts>, val more: Int, val moreAtLeast: Boolean = false)

private val CANDIDATE = Regex("https?://[^\\s<>()\\[\\]\"'`]+", RegexOption.IGNORE_CASE)
private val ARTIFACT_PATH = Regex("^/artifact/([A-Za-z0-9_-]{1,200})/?$")

/** The page that the address [raw] is: `https://<host>/artifact/<id>`, with no user part, port, query or fragment; null for anything else. */
private fun pageOf(raw: String, hosts: Set<String>): String? {
  val trimmed = raw.trimEnd('.', ',', ';', ':', '!', '?', '*')
  val uri = try { URI(trimmed) } catch (_: Exception) { return null }
  if (!uri.scheme.equals("https", ignoreCase = true)) return null
  if (uri.rawUserInfo != null || uri.port != -1) return null
  val host = uri.host?.lowercase() ?: return null
  if (host !in hosts) return null
  val id = ARTIFACT_PATH.matchEntire(uri.rawPath ?: return null)?.groupValues?.get(1) ?: return null
  return "https://$host/artifact/$id"
}

/** The most different links past [PAGE_LINKS_MAX] that are told apart; past them each link is counted as one more. */
private const val EXTRA_KEPT = 10_000

/** Counts the links past the first [PAGE_LINKS_MAX], each once, up to [EXTRA_KEPT]; past that it says only that there were more ([atLeast]). Memory stays bounded. */
private class Extras {
  private val seen = HashSet<String>()
  val count: Int get() = seen.size
  var atLeast = false
    private set

  fun add(url: String) {
    if (url in seen) return
    if (seen.size < EXTRA_KEPT) seen += url else atLeast = true
  }
}

/** The first [PAGE_LINKS_MAX] pages of [text], once each, in the order written, and how many more there were: collected within bounds. */
private fun boundedLinks(text: String, hosts: List<String>): Pair<List<String>, Int> {
  val allowed = hosts.mapTo(HashSet()) { it.lowercase() }
  if (allowed.isEmpty()) return emptyList<String>() to 0
  val first = LinkedHashSet<String>()
  val extras = Extras()
  for (found in CANDIDATE.findAll(text)) {
    val url = pageOf(found.value, allowed) ?: continue
    if (url in first) continue
    if (first.size < PAGE_LINKS_MAX) first += url else extras.add(url)
  }
  return first.toList() to extras.count
}

/** The pages [text] links to (the spec's rules: https only, a host exactly one of [hosts], no user part, path `/artifact/<id>`, query and fragment dropped), at most [PAGE_LINKS_MAX]. */
fun artifactLinks(text: String, hosts: List<String>): List<String> = boundedLinks(text, hosts).first

/** How many pages of [text] [artifactLinks] left out: for `and 250 more links in «…»`. */
fun moreLinks(text: String, hosts: List<String>): Int = boundedLinks(text, hosts).second

private val LINK_WORDS = Regex("\\[([^\\]\\n]{1,300})]\\(\\s*<?(https://[^\\s)>]+)")

/** The turn each item stands in, counted from 1 by the messages that started one. */
private fun turns(items: List<TranscriptItem>): List<Int> {
  var turn = 0
  return items.map { item ->
    if (j3.ui.chat.startsTurn(item)) turn++
    turn
  }
}

/** The pages the agent's messages of [items] link to: one per link, with its latest turn and the words of its first link that had any. */
fun artifactPages(items: List<TranscriptItem>, hosts: List<String>): PagesFound {
  val allowed = hosts.mapTo(HashSet()) { it.lowercase() }
  // At most [PAGE_LINKS_MAX] pages are held, with their words; the rest are only counted.
  val latest = LinkedHashMap<String, Int>()
  val words = HashMap<String, String>()
  val extras = Extras()
  if (allowed.isEmpty()) return PagesFound(emptyList(), 0)
  for ((item, turn) in items.zip(turns(items))) {
    if (item !is TranscriptItem.AgentMessage) continue
    for (found in CANDIDATE.findAll(item.text)) {
      val url = pageOf(found.value, allowed) ?: continue
      if (url in latest || latest.size < PAGE_LINKS_MAX) latest[url] = turn else extras.add(url)
    }
    for (found in LINK_WORDS.findAll(item.text)) {
      val url = pageOf(found.groupValues[2], allowed) ?: continue
      if (url !in latest || url in words) continue
      val said = lineOf(found.groupValues[1], 120).trim()
      if (said.isNotEmpty()) words[url] = said
    }
  }
  return PagesFound(latest.map { (url, turn) -> PageFacts(url, words[url], turn) }, extras.count, extras.atLeast)
}

private val PICTURE_END = Regex("\\.(?:png|jpe?g|gif|webp|svg)$", RegexOption.IGNORE_CASE)

/** The most pictures listed for one thread. */
const val PICTURES_MAX = 500

/** Letters a path word of a picture may hold: a backslash, a percent sign or anything else make it no path here. */
private fun pathWord(word: String): Boolean = word.length in 5..1000 && word.all { it.isLetterOrDigit() || it == '_' || it == '.' || it == '/' || it == '-' }

/** A path an edit wrote, taken as it is: spaces and any letters, but no backslash, no percent sign, no control letter, and not too long. */
private fun editPath(path: String): Boolean = path.length in 5..1000 && path.none { it == '\\' || it == '%' || it.isISOControl() }

/** The words of [text] that are paths of pictures, read word by word: linear, whatever the text. */
private fun pictureWords(text: String): Sequence<String> =
  text.splitToSequence(' ', '\n', '\t', '\r', '(', ')', '[', ']', '<', '>', '"', '\'', '`', ',', ';')
    .map { it.trimEnd('.', ':', '!', '?', '*') }
    .filter { pathWord(it) && PICTURE_END.containsMatchIn(it) }

/** [path] from the top of [folder] when it lies inside it, by its words alone (`..` that leaves it, another folder: null). The disk is not asked. */
fun insideFolder(path: String, folder: String): String? {
  val top = try { java.nio.file.Path.of(folder).normalize() } catch (_: Exception) { return null }
  val given = try { java.nio.file.Path.of(path) } catch (_: Exception) { return null }
  val resolved = (if (given.isAbsolute) given else top.resolve(given)).normalize()
  if (!resolved.startsWith(top) || resolved == top) return null
  return top.relativize(resolved).joinToString("/")
}

/**
 * The pictures of [items] inside the thread's [folder]: files the agent's edits wrote and paths its messages name,
 * one per path with its latest turn, in the order first met. A path outside the folder is not listed.
 */
fun picturesOf(items: List<TranscriptItem>, folder: String, exists: (String) -> Boolean = { true }): List<FileFacts> {
  val latest = LinkedHashMap<String, FileFacts>()
  val edited = HashSet<String>()
  val fromMessageOnly = HashSet<String>()
  for ((item, turn) in items.zip(turns(items))) {
    val (named, fromMessage) = when (item) {
      is TranscriptItem.AgentMessage -> pictureWords(item.text) to true
      is TranscriptItem.ToolCall -> (if (item.kind == "edit" && !item.interrupted) (listOfNotNull(item.diff?.path) + item.paths).asSequence().filter { PICTURE_END.containsMatchIn(it) && editPath(it) } else emptySequence()) to false
      else -> emptySequence<String>() to false
    }
    // The limit holds while the paths are read: a message of a hundred thousand names reads no more than it lists.
    // A picture already listed keeps its latest turn; a new one past the limit is not taken. Words are only read here: the disk is asked of the listed ones alone.
    for (path in named) {
      val inside = insideFolder(path, folder) ?: continue
      if (inside in latest || latest.size < PICTURES_MAX) {
        latest[inside] = FileFacts(inside, "", turn)
        if (fromMessage) {
          if (inside !in edited) fromMessageOnly += inside
        }
        else {
          edited += inside
          fromMessageOnly -= inside
        }
      }
    }
  }
  for (key in fromMessageOnly.toList()) {
    if (!exists(key)) latest.remove(key)
  }
  val remaining = (PICTURES_MAX - latest.size).coerceAtLeast(0)
  for (pic in subagentPicturesOf(items, folder, exists).take(remaining)) {
    val existing = latest[pic.path]
    if (existing != null) latest[pic.path] = existing.copy(turn = maxOf(existing.turn, pic.turn), subagent = true)
    else latest[pic.path] = pic
  }
  return latest.values.toList()
}

/**
 * The rows the window shows: of the tab [filter] (null: all) and whose title, path, detail or fact holds [query] (case aside); the
 * [pinned] ones first, in the order they were pinned, then the rest newest first — the newest thread first, and in
 * a thread the latest turn first.
 */
fun artifactRows(rows: List<ArtifactRow>, filter: ArtifactKind?, query: String, pinned: List<String>): List<ArtifactRow> {
  val words = query.trim()
  fun holds(row: ArtifactRow) = listOfNotNull(row.title, row.path, row.detail, row.fact).any { it.contains(words, ignoreCase = true) }
  val kept = rows.filter { (filter == null || it.kind == filter) && (words.isEmpty() || holds(it)) }
  val byId = kept.associateBy { it.id }
  val first = pinned.distinct().mapNotNull { byId[it] }
  val firstIds = first.mapTo(HashSet()) { it.id }
  val threadAt = HashMap<String, Int>()
  for (row in rows) threadAt.putIfAbsent(row.threadId, threadAt.size)
  val rest = kept.filter { it.id !in firstIds }.sortedWith(compareBy<ArtifactRow>({ threadAt[it.threadId] ?: 0 }, { -it.turn }))
  return first + rest
}

/** The [count] newest rows of one thread, the latest turn first: Details › Artifacts. */
fun newestArtifacts(rows: List<ArtifactRow>, count: Int = 3): List<ArtifactRow> = rows.sortedByDescending { it.turn }.take(count)

/** `and 250 more links in «Fix paste»` for a thread whose links were more than the window takes; null when none were left out. */
fun moreLine(thread: ArtifactFacts): String? {
  val more = thread.moreLinks.takeIf { it > 0 } ?: return null
  val name = lineOf(thread.threadTitle.take(480), 120).ifEmpty { "thread" }
  val count = String.format(java.util.Locale.US, "%,d", more)
  // Past the links told apart the count is a floor: said as one.
  return if (thread.moreAtLeast) "and more than $count more links in «$name»" else "and $count more link${if (more == 1) "" else "s"} in «$name»"
}

/** [hosts] with the host [raw] added: a plain host name, in small letters, kept once. Anything else leaves them as they are. */
fun withHost(hosts: List<String>, raw: String): List<String> {
  val host = raw.trim().lowercase()
  if (!pageHost(host)) return hosts
  return if (host in hosts) hosts else hosts + host
}

/** The most rows kept pinned: past it, the oldest pin goes. */
const val PINS_MAX = 200

/** The pins after [id] was pinned ([pin]) or unpinned: a new pin goes last, kept once, and no more than [PINS_MAX] are kept. */
fun pinsAfter(pins: List<String>, id: String, pin: Boolean): List<String> = if (pin) ((pins - id) + id).takeLast(PINS_MAX) else pins - id

/** The pins without those of the thread [threadId]: what a deleted thread had pinned goes with it. */
fun pinsWithout(pins: List<String>, threadId: String): List<String> = pins.filterNot { it.startsWith("$threadId:") }

private val HOST_LABEL = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

/** Whether [host] is a host name a page can be of: labels of letters, digits and dashes, none starting or ending with a dash, at most 253 long. */
fun pageHost(host: String): Boolean {
  val labels = host.split('.')
  // The last label starts with a letter: an address parser takes `example.123` and `example.1a` for no host.
  return host.length in 1..253 && labels.all { HOST_LABEL.matches(it) } && labels.last().first().isLetter()
}

/** Drops the pins of the deleted thread [threadId] from those [pins] says, through [change]; writes nothing when it had none. */
fun dropPinsOf(threadId: String, pins: () -> List<String>, change: ((List<String>) -> List<String>) -> Unit) {
  if (pins().none { it.startsWith("$threadId:") }) return
  change { pinsWithout(it, threadId) }
}

/**
 * [dropPinsOf] on j3's settings, once they are read: a thread deleted while they load loses its pins too. Every
 * delete of a thread, the app's and dev cleanup's, takes this step.
 */
fun dropPinsOf(threadId: String) {
  val settings = j3.settings.J3SettingsService.getInstance()
  settings.whenLoaded {
    // Runs later, on its own: a failure here is logged by its class as one at the delete is.
    try {
      dropPinsOf(threadId, { settings.values.value.artifactPins }) { edit -> settings.change { it.copy(artifactPins = edit(it.artifactPins)) } }
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      ArtifactsLog.warn("The pins of a deleted thread were not dropped: ${e.javaClass.simpleName}")
    }
  }
}

private val ArtifactsLog = com.intellij.openapi.diagnostic.logger<PageFacts>()

/** [dropPinsOf] after a delete: a cancel goes on, any other failure is logged by its class alone and the delete stands. */
fun dropPinsAfterDelete(threadId: String) {
  try {
    dropPinsOf(threadId)
  }
  catch (e: kotlinx.coroutines.CancellationException) {
    throw e
  }
  catch (e: Exception) {
    ArtifactsLog.warn("The pins of a deleted thread were not dropped: ${e.javaClass.simpleName}")
  }
}

/** [hosts] without [host], in any case. The last one may go: then no page is listed. */
fun withoutHost(hosts: List<String>, host: String): List<String> = hosts.filterNot { it.equals(host.trim(), ignoreCase = true) }

/** The tooltip of a host chip's ×. */
fun removeHostTip(host: String): String = "Remove $host"
