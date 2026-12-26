package j3.settings

import j3.J3Paths
import j3.permissions.PermissionMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Which events of a thread are told to the user, and how. */
@Serializable
data class NotifySettings(
  /** An approval is needed or a question is open. */
  val approval: Boolean = true,
  val finished: Boolean = true,
  val failed: Boolean = true,
  val limited: Boolean = true,
  val sound: Boolean = false,
  /** Also for the thread in front while j3 is the active application. */
  val whileActive: Boolean = false,
)

/**
 * What a new thread starts with. Null is "no choice": the agent of the last thread, the agent's own model and
 * effort, and a worktree when the last thread of the project had one.
 */
@Serializable
data class NewThreadDefaults(
  val agentId: String? = null,
  /** Of the agent [agentId], in the agent's own ids. Not used for another agent. */
  val modelId: String? = null,
  val effortId: String? = null,
  val permissionMode: PermissionMode = PermissionMode.AUTO,
  /** True for a worktree of the thread's own, false for the checkout of the project. */
  val worktree: Boolean? = null,
  /** The thread starts in Plan mode, and goes on with [permissionMode] after the plan. Only for an agent that has Plan. */
  val startInPlan: Boolean = false,
  /** The user picked [permissionMode] on the page: else a Supervised stored before is the old default, not a choice. */
  val permissionModeChosen: Boolean = false,
)

/** Where worktrees are made and which are removed without a question. */
@Serializable
data class WorktreeSettings(
  /** The folder worktrees are made in; null for `worktrees` in j3's home. */
  val root: String? = null,
  /** Remove the worktree of a settled thread when nothing in it would be lost. */
  val cleanSettled: Boolean = false,
  /** The same for a deleted thread. */
  val cleanDeleted: Boolean = false,
  /** What the names of new thread branches start with; null for `j3/`. */
  val branchPrefix: String? = null,
)

/**
 * An agent the user added: a program that speaks ACP on its standard input and output. [command] is the program and
 * its arguments as they are handed to the system, with no shell between. It runs in the user's own environment:
 * j3 keeps no variables for it, so no key or token is stored here.
 */
@Serializable
data class CustomAgent(val id: String, val name: String, val command: List<String>)

/**
 * The program the user located for a built-in agent: the agent's [id] and the whole [path] of its vendor's program.
 * Kept as a list of entries with ids, so that taking one out reaches the file.
 */
@Serializable
data class AgentProgram(val id: String, val path: String)

/** What happens to a thread whose turn a usage limit ends: the note asks the user, or the thread goes on at the reset. */
enum class OnLimit(val label: String) { PAUSE("Pause and ask"), RESUME_AT_RESET("Resume at reset") }

/** Where a plain click on a web link in a thread opens (#129): System browser at first while j3's browser is in beta. */
enum class LinkOpen(val label: String) { SYSTEM("System browser"), J3("j3") }

/** Everything this version knows of `settings.json`. */
@Serializable
data class SettingsValues(
  val notify: NotifySettings = NotifySettings(),
  val defaults: NewThreadDefaults = NewThreadDefaults(),
  val worktrees: WorktreeSettings = WorktreeSettings(),
  val customAgents: List<CustomAgent> = emptyList(),
  /** The welcome page was shown and left. */
  val welcomed: Boolean = false,
  /** What is selected in a file of a thread goes with the thread's next message by itself. Off: only the key attaches it. */
  val selectionWithMessage: Boolean = true,
  /**
   * How many agents were taken out because their command names a key. A number only: a name can hold the key.
   * It stays, in the file too, until the user closes the warning about them.
   */
  val droppedAgentCount: Int = 0,
  /** The number keys of the windows that came with the stripes' order (⌘3 to ⌘8) are j3's. Off after `Revert`. */
  val windowKeys: Boolean = true,
  /** The notice about those keys was shown: it is shown once. */
  val windowKeysSaid: Boolean = false,
  /** The vendors' programs the user located, by agent; an agent without an entry is looked for on `PATH`. */
  val agentPrograms: List<AgentProgram> = emptyList(),
  /** The user's standing choice for each thread a limit stops from the moment it is stored. */
  val onLimit: OnLimit = OnLimit.PAUSE,
  /** Settings › Plugins may ask the plugin marketplace for its list. Off until the user turns it on: then j3 asks no plugin server. */
  val pluginMarketplace: Boolean = false,
  /** The agents the user turned off in `Show in pickers` (Settings › Agents), by id: the pickers leave them out. Ids only. */
  val hiddenAgents: List<String> = emptyList(),
  /** Settings › Git and pull requests › Create pull requests as drafts: the sheet's Draft box starts ticked. */
  val pullDrafts: Boolean = true,
  /** Settings › Git and pull requests › Fetch from remotes in the background. Off until the user turns it on: then nothing fetches by itself. */
  val gitBackgroundFetch: Boolean = false,
  /** Settings › Artifacts › Pages from: the hosts whose `https://<host>/artifact/…` links are listed as pages. */
  val artifactHosts: List<String> = j3.artifacts.DEFAULT_PAGE_HOSTS,
  /** The rows pinned in the Artifacts window, by their ids, in the order they were pinned. */
  val artifactPins: List<String> = emptyList(),
  /** Settings › Agents › Look for new versions of agents: the page asks the public places for the newest versions. On by default; off: nobody is asked. */
  val agentVersionLook: Boolean = true,
  /** Settings › Agents › Download adapters in the background: an agent that is there gets its adapter before the first message. On by default; off: it comes with that message. */
  val adapterFetch: Boolean = true,
  /** Settings › Agents › Look for new versions of j3: Check for Updates asks GitHub for j3's newest release. On by default; off: nothing is asked. */
  val j3VersionLook: Boolean = true,
  /** Settings › Agents › Suggest the next message: after a reply the empty box offers one. On by default; off: none is shown and none is asked for. */
  val suggestNextMessage: Boolean = true,
  /** Settings › Agents › Keep the computer awake while agents work (#132). On by default. */
  val keepAwake: Boolean = true,
  /** Settings › Agents › Remind agents of j3’s tools (#126): j3 says in front of a message when to use them. On by default. */
  val remindTools: Boolean = true,
  /** Settings › Appearance › Motion: System follows macOS Reduce motion, power save and remote sessions; On always moves; Off never does. */
  val motion: j3.ui.kit.MotionSetting = j3.ui.kit.MotionSetting.SYSTEM,
  /** Saved GitHub Projects v2 board choice per project path (#92). */
  val projectBoards: Map<String, j3.talk.ProjectBoardChoice> = emptyMap(),
  /** Settings › Browser › Open links of a thread in (#129): System browser at first while in beta. */
  val linkOpen: LinkOpen = LinkOpen.SYSTEM,
)

/** The version of the file this j3 writes. A file with a higher one is not read. A file without one is of version 1. */
private const val VERSION = 1

/** One read or write of a settings file at a time in this process, whoever does it. */
private val DISK = Any()

/**
 * j3's own settings, in `~/.j3/settings.json`. They are read once with [load] and kept in memory.
 *
 * A file that cannot be read, or that a newer j3 wrote, gives the defaults. It is moved to `settings.json.bad`
 * first, and if that fails nothing is written for the rest of the run: the file is never written over.
 *
 * [load], [save], [update] and [updateAll] work on the disk. [set] and [change] do not.
 */
class J3Settings(
  private val file: Path = J3Paths.home().resolve("settings.json"),
  private val keepAside: (Path) -> Unit = ::moveAside,
  /** Told what happened to a file that was not used. */
  private val notice: (String) -> Unit = {},
) {
  // A value of a newer j3 that this version does not know, such as a permission mode, gives the default of its setting.
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true; coerceInputValues = true }
  /** Guards what is in memory. Never held during work on the disk: the UI thread takes it. */
  private val lock = Any()

  private val _values = MutableStateFlow(SettingsValues())
  private val _notify = MutableStateFlow(NotifySettings())

  /** The changes made before the file was read, in their order: they are made again to what the file holds. Used under [lock]. */
  private var early: ArrayList<(SettingsValues) -> SettingsValues>? = ArrayList()

  /** The file could not be read and could not be moved aside. */
  @Volatile
  private var blocked = false

  /** The file could not be read and was moved aside: the defaults are in use. */
  @Volatile
  var keptAside = false
    private set

  /** There were neither settings nor threads as the settings were read: a new installation. */
  @Volatile
  var firstStart = false
    private set

  /** The file could not be read and could not be moved aside: nothing is written in this run. */
  val isBlocked: Boolean get() = blocked

  /** The file as it was last read or written here, with the fields this version does not know. Used under [DISK]. */
  private var read: JsonObject? = null

  /** A hash of the bytes of the file as it was last read or written here; null when there was no file. Used under [DISK]. */
  private var readHash: String? = null

  /**
   * The settings this version knows as the file held them when it was last read or written here. A write changes
   * in the file only what differs from this. Without a file these are the defaults. Used under [DISK].
   */
  private var base: JsonObject = encoded(SettingsValues())

  /**
   * The ids of the agents that were taken out for a key in their command and may still be in the file. No write
   * puts an agent with such an id into the file, and the next write takes it out. Used under [lock].
   */
  private val droppedIds = HashSet<String>()

  val values: StateFlow<SettingsValues> = _values

  val notify: StateFlow<NotifySettings> = _notify

  fun load() {
    synchronized(DISK) {
      // Only `notExists` says that there is none: a file in a folder that refuses a look at it is there for all j3 knows, and is no first start.
      val loaded = if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) null else readFile()
      read = loaded?.whole
      readHash = loaded?.hash
      // The file that was moved aside says so in the next start, when there is no other: nothing may have been saved since.
      val refused = loaded == null && (keptAside || blocked || Files.exists(asideOf(file), java.nio.file.LinkOption.NOFOLLOW_LINKS))
      if (loaded == null && !refused && early != null) firstStart = noThreadsBeside(file)
      synchronized(lock) {
        val before = early
        early = null
        // A second read replaces nothing: what is in memory is newer than the file.
        if (loaded != null && before != null) {
          put(loaded.values)
          // As the file holds them: an agent that was counted now is not in the file's count, and the next write puts it there.
          base = encoded(_values.value.copy(droppedAgentCount = loaded.values.droppedAgentCount))
          put(before.fold(_values.value) { values, change -> change(values) })
        }
        // The file has the user's choices, and nobody can read them: what would send words of theirs somewhere, or download something, counts as refused, until
        // they say yes on the page, which shows it as off.
        else if (before != null && refused) put(before.fold(SettingsValues(suggestNextMessage = false, adapterFetch = false)) { values, change -> change(values) })
      }
    }
  }

  /** Whether the folder of the threads beside [file] is not there, or empty. False when it cannot be read. */
  private fun noThreadsBeside(file: Path): Boolean {
    val threads = file.resolveSibling("threads")
    if (Files.notExists(threads, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true
    return try { Files.newDirectoryStream(threads).use { !it.iterator().hasNext() } } catch (_: java.io.IOException) { false }
  }

  private class Loaded(val whole: JsonObject, val values: SettingsValues, val hash: String)

  /** [whole] with a stored default mode Plan as [migrated] reads it: Supervised, and a start in Plan mode. */
  private fun migratedFile(whole: JsonObject): JsonObject {
    val defaults = whole["defaults"] as? JsonObject ?: return whole
    if ((defaults["permissionMode"] as? JsonPrimitive)?.takeIf { it.isString }?.content != PermissionMode.PLAN.name) return whole
    val moved = JsonObject(defaults + ("permissionMode" to JsonPrimitive(PermissionMode.SUPERVISED.name)) + ("startInPlan" to JsonPrimitive(true)))
    return JsonObject(whole + ("defaults" to moved))
  }

  /** [whole] without the one reviewer for all threads that an earlier j3 kept: each thread has its own now, and the next write takes it out (#93). */
  private fun withoutReviewer(whole: JsonObject): JsonObject = if (REVIEWER_FOR_ALL in whole) JsonObject(whole - REVIEWER_FOR_ALL) else whole

  /** [whole] with each of [ASKS_FIRST] off when it has a value for it that is not `true`, such as `null`: only a missing one is the default, on. */
  private fun withClearNo(whole: JsonObject): JsonObject {
    val unclear = ASKS_FIRST.filter { key -> whole[key].let { it != null && it != JsonPrimitive(true) } }
    return if (unclear.isEmpty()) whole else JsonObject(whole + unclear.associateWith { JsonPrimitive(false) })
  }

  private fun hashOf(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun encoded(values: SettingsValues): JsonObject = json.encodeToJsonElement(SettingsValues.serializer(), values) as JsonObject

  /**
   * [whole] without the agents whose command names a key. The file is kept in memory for the next write, and a key
   * is not kept: such an agent is not in what is kept, and so not in what is written.
   */
  private fun withoutKeyed(whole: JsonObject): JsonObject {
    val agents = whole["customAgents"] as? JsonArray ?: return whole
    val kept = agents.filterNot { entry ->
      val command = ((entry as? JsonObject)?.get("command") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
      command != null && j3.agents.carriesSecret(command)
    }
    return if (kept.size == agents.size) whole else JsonObject(whole + ("customAgents" to JsonArray(kept)))
  }

  /**
   * [whole] without the names that an earlier j3 wrote for the agents it took out, and with their number added to
   * the count. A name can hold a key: it is not kept, and so not in what is written.
   */
  private fun withoutNames(whole: JsonObject): JsonObject {
    if (DROPPED_NAMES !in whole) return whole
    val names = (whole[DROPPED_NAMES] as? JsonArray)?.size ?: 0
    val counted = (whole[DROPPED_COUNT] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: 0
    return JsonObject(whole - DROPPED_NAMES + (DROPPED_COUNT to JsonPrimitive(maxOf(0, counted) + names)))
  }

  /**
   * The file and what this version reads in it. Null, with the file moved aside, when it cannot be used. What is
   * kept of the file as a whole has no agent with a key ([withoutKeyed]) and no name of one that was taken out
   * ([withoutNames]). The settings read from it still have the agents with a key: whoever takes them counts them.
   */
  private fun readFile(): Loaded? {
    var why = "could not be read"
    val loaded = try {
      val bytes = Files.readAllBytes(file)
      val whole = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as JsonObject
      val version = whole["version"]
      if (version != null && ((version as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: Int.MAX_VALUE) > VERSION) {
        why = "was written by a newer j3 (version $version)"
        null
      }
      // A default mode Plan of an older j3 is read as Supervised that starts in Plan ([migrated]), in what is kept of
      // the file too: the next write puts the migrated defaults there, and a Normal mode chosen later is not undone.
      else migratedFile(withoutNames(withClearNo(withoutReviewer(whole)))).let { Loaded(withoutKeyed(it), json.decodeFromJsonElement(SettingsValues.serializer(), it), hashOf(bytes)) }
    }
    catch (_: Exception) {
      null
    }
    if (loaded != null) return loaded
    try {
      keepAside(file)
      keptAside = true
      notice("${file.fileName} $why. The defaults are used, and the file is kept beside it as ${file.fileName}.bad.")
    }
    catch (_: Exception) {
      blocked = true
      notice("${file.fileName} $why and could not be moved aside. The defaults are used and nothing is written in this run.")
    }
    return null
  }

  /**
   * Under [lock]. An agent whose command names a key or a token is not kept in memory: it is counted in
   * [SettingsValues.droppedAgentCount], where the count stays until the user closes the warning about it. Nothing
   * of the agent is kept, its name neither: a name can hold the key. The agent itself leaves the file at the next write.
   */
  private fun put(values: SettingsValues) {
    val bad = values.customAgents.filter { j3.agents.carriesSecret(it.command) }
    val fresh = bad.count { it.id !in droppedIds }
    for (agent in bad) droppedIds += agent.id
    // The agents are not named: a name could be the key.
    if (fresh > 0) notice("$fresh custom ${if (fresh == 1) "agent was" else "agents were"} not kept: the command carries a key or a token, and j3 does not keep those.")
    _values.value = if (bad.isEmpty()) values
                    else values.copy(customAgents = values.customAgents - bad.toSet(), droppedAgentCount = maxOf(0, values.droppedAgentCount) + fresh)
    _notify.value = values.notify
  }

  /** Changes the settings in memory only. [save] writes them. Gives the settings as they are afterwards. */
  fun change(how: (SettingsValues) -> SettingsValues): SettingsValues = synchronized(lock) {
    early?.add(how)
    put(how(_values.value))
    _values.value
  }

  /** [change] for the notifications alone. */
  fun set(value: NotifySettings) {
    change { it.copy(notify = value) }
  }

  /**
   * The file as it is now. When it is not the file this instance last read or wrote, it is read again: another j3,
   * or the user, changed it. Null when it cannot be used and nothing may be written. Under [DISK].
   */
  private fun fileNow(): JsonObject? {
    if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return noFile()
    // It cannot be looked at now: it is not known to be gone, so nothing is written over it. The next write looks again.
    if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null
    val hash = try { hashOf(Files.readAllBytes(file)) } catch (_: java.io.IOException) { null }
    if (hash != null && hash == readHash) return read ?: JsonObject(emptyMap())
    // Moved aside when it cannot be read, as at the start: it is never written over.
    val loaded = readFile() ?: run {
      // As at the start: that file can hold a no that nobody can read. A yes that the user gives with this very write stands.
      synchronized(lock) {
        if (base[SUGGESTS] == JsonPrimitive(true)) put(_values.value.copy(suggestNextMessage = false))
        if (base[ADAPTERS] == JsonPrimitive(true)) put(_values.value.copy(adapterFetch = false))
      }
      return if (blocked) null else noFile()
    }
    // An agent with a key that came into the file meanwhile is not in what is written. It is counted for the warning.
    val keyed = loaded.values.customAgents.filter { j3.agents.carriesSecret(it.command) }
    if (keyed.isNotEmpty()) synchronized(lock) { put(_values.value.copy(customAgents = _values.value.customAgents + keyed)) }
    return loaded.whole
  }

  /** There is no file to go by: every setting in memory that is not a default is written. Under [DISK]. */
  private fun noFile(): JsonObject {
    base = encoded(SettingsValues())
    return JsonObject(emptyMap())
  }

  private fun idOf(entry: kotlinx.serialization.json.JsonElement): String? = ((entry as? JsonObject)?.get("id") as? JsonPrimitive)?.content

  /**
   * A list of entries with ids, as it is written: [now] with what changed in the file meanwhile. Null for a list
   * that the file does not have and that was not changed here. A list that the file does not have and that was
   * changed here is written as what was changed: the file had its entries taken out, as far as it had any.
   *
   * An entry is changed here in the fields that differ from [was], and only those are written into it. An entry
   * that only the file has stays: another j3 added it. An entry the file no longer has and that was not changed
   * here is gone. The ids in [dropped] are never written: they are of agents that were taken out for a key. The
   * order is the file's, unless the order was changed here.
   */
  private fun mergedList(there: JsonArray?, was: JsonArray?, now: JsonArray, dropped: Set<String>): JsonArray? {
    // A list of plain values, such as names, is one value: it is written when it was changed here.
    if ((now + was.orEmpty() + there.orEmpty()).none { idOf(it) != null }) return if (now != was) now else there
    if (now.any { idOf(it) == null }) return if (now != was) now else there
    // A list the file no longer has is an empty one: what was taken out of it there is not put back from here.
    if (there == null && now == was) return null
    val theirs = there.orEmpty()
    val thereById = theirs.filter { idOf(it) != null }.associateBy { idOf(it)!! }
    val wasById = was.orEmpty().filter { idOf(it) != null }.associateBy { idOf(it)!! }
    val mine = now.associateBy { idOf(it)!! }
    val kept = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    for ((id, entry) in mine) {
      val other = thereById[id] as? JsonObject
      val before = wasById[id] as? JsonObject
      val changedHere = entry != before
      when {
        other == null -> if (changedHere) kept[id] = entry
        // What the entry holds beside that stays: a field another j3 changed, and a field this version does not know.
        changedHere -> kept[id] = JsonObject(other + (entry as JsonObject).filter { (field, value) -> before == null || value != before[field] })
        else -> kept[id] = other
      }
    }
    fun stays(entry: kotlinx.serialization.json.JsonElement): Boolean {
      val id = idOf(entry) ?: return true
      return id !in mine && id !in dropped && id !in wasById
    }
    // The order was changed here when the entries that were there stand otherwise, or a new one stands before one of them.
    val ids = mine.keys.toList()
    val reordered = ids.filter { it in wasById } != wasById.keys.filter { it in mine } ||
                    ids.indexOfFirst { it !in wasById }.let { first -> first >= 0 && first < ids.indexOfLast { it in wasById } }
    return JsonArray(
      if (reordered) kept.values + theirs.filter(::stays)
      else theirs.mapNotNull { entry -> idOf(entry)?.let { kept[it] } ?: entry.takeIf(::stays) } + kept.filterKeys { it !in thereById }.values
    )
  }

  /**
   * The file as it is written: [there] with what was changed here since [base], and the fields nobody here knows.
   * A setting that the file does not have and that was not changed here is not written: it has its default.
   */
  private fun merged(there: JsonObject, now: JsonObject, dropped: Set<String>): JsonObject {
    val known = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    for ((key, value) in now) {
      val other = there[key]
      val was = base[key]
      when (value) {
        is JsonObject -> {
          val wasFields = was as? JsonObject
          val removed = if (key == "projectBoards" && wasFields != null) wasFields.keys - value.keys else emptySet()
          val fields = ((other as? JsonObject).orEmpty() - removed) + value.filter { (field, mine) -> mine != wasFields?.get(field) }
          if (fields.isNotEmpty() || other != null) known[key] = JsonObject(fields)
        }
        is JsonArray -> mergedList(other as? JsonArray, was as? JsonArray, value, dropped)?.let { known[key] = it }
        else -> if (value != was) known[key] = value else if (other != null) known[key] = other
      }
    }
    return JsonObject(mapOf("version" to JsonPrimitive(VERSION)) + there.filterKeys { it != "version" } + known)
  }

  /**
   * [was] updated with what [after] took from the file, while keeping every local change in [before] relative to [was]
   * unsaved. Used so a failed write does not turn values read from another j3 into local changes on the next save.
   */
  private fun adoptedBase(was: JsonObject, before: JsonObject, after: JsonObject): JsonObject {
    fun adoptedObject(w: JsonObject?, b: JsonObject, a: JsonObject): JsonObject {
      val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
      for (field in (w?.keys.orEmpty() + b.keys + a.keys)) {
        val value = if (b[field] != w?.get(field)) w?.get(field) else a[field]
        if (value != null) out[field] = value
      }
      return JsonObject(out)
    }
    fun adoptedList(w: JsonArray?, b: JsonArray, a: JsonArray): JsonArray? {
      if ((b + w.orEmpty() + a).none { idOf(it) != null } || b.any { idOf(it) == null }) return if (b != w) w else a
      val wasById = w.orEmpty().filter { idOf(it) != null }.associateBy { idOf(it)!! }
      val beforeById = b.associateBy { idOf(it)!! }
      val afterById = a.filter { idOf(it) != null }.associateBy { idOf(it)!! }
      val ids = beforeById.keys.toList()
      val reordered = ids.filter { it in wasById } != wasById.keys.filter { it in beforeById } ||
                      ids.indexOfFirst { it !in wasById }.let { first -> first >= 0 && first < ids.indexOfLast { it in wasById } }
      fun kept(id: String): JsonObject? {
        val wEntry = wasById[id] as? JsonObject
        val bEntry = beforeById[id] as? JsonObject
        val aEntry = afterById[id] as? JsonObject
        return when {
          wEntry == null && bEntry != null -> null
          wEntry == null -> aEntry
          bEntry == null -> wEntry
          aEntry == null -> null
          bEntry == wEntry -> aEntry
          else -> adoptedObject(wEntry, bEntry, aEntry)
        }
      }
      val order = if (reordered) (wasById.keys + afterById.keys) else (afterById.keys + wasById.keys)
      return JsonArray(order.mapNotNull(::kept))
    }
    val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    for ((key, bVal) in before) {
      val wVal = was[key]
      val aVal = after[key]
      val next = when {
        bVal is JsonObject && aVal is JsonObject -> adoptedObject(wVal as? JsonObject, bVal, aVal)
        bVal is JsonArray && aVal is JsonArray -> adoptedList(wVal as? JsonArray, bVal, aVal)
        bVal != wVal -> wVal
        else -> aVal
      }
      if (next != null) out[key] = next
    }
    return JsonObject(out)
  }

  /**
   * Writes the settings as they are now. Only what was changed here since the file was last read or written is
   * changed in the file: what another j3 or the user wrote meanwhile stays, and so do the fields this version does
   * not know. What the file held beside that is taken into memory: true when that changed the settings in memory.
   * The file is written beside its place under a name of its own and moved in. One write at a time in this process.
   *
   * A file that changes between the look at it and the move is written over: nothing locks the file.
   */
  fun save(): Boolean {
    synchronized(DISK) {
      if (blocked) return false
      Files.createDirectories(file.parent)
      val there = fileNow() ?: return false
      while (true) {
        val mine = _values.value
        val mineEncoded = encoded(mine)
        // The agents that were taken out for a key leave the file with this write. Their count stays in it.
        val dropped = synchronized(lock) { droppedIds.toSet() }
        val whole = merged(there, mineEncoded, dropped)
        val taken = try {
          json.decodeFromJsonElement(SettingsValues.serializer(), whole)
        }
        catch (_: Exception) {
          mine
        }
        // In one step with the check that nothing was changed in memory meanwhile: such a change is not lost.
        // The settings as the file will hold them, for this version; null when memory changed and the file is made again.
        val settled = synchronized(lock) {
          if (_values.value != mine) return@synchronized null
          if (taken != mine) put(taken)
          _values.value
        } ?: continue
        // What was taken into memory from the file counts as already known, so a failed write does not mistake it for a local change later.
        if (settled != mine) base = adoptedBase(base, mineEncoded, encoded(settled.copy(droppedAgentCount = taken.droppedAgentCount)))
        val text = json.encodeToString(JsonObject.serializer(), whole)
        val temp = Files.createTempFile(file.parent, "settings", ".tmp")
        try {
          Files.writeString(temp, text)
          Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        finally {
          Files.deleteIfExists(temp)
        }
        // Only now: a write that failed is made again with the same agents left out.
        synchronized(lock) { droppedIds -= dropped }
        read = whole
        readHash = hashOf(text.toByteArray(Charsets.UTF_8))
        // As the file holds them: an agent that was counted in this write's last step is not in the file's count yet.
        base = encoded(settled.copy(droppedAgentCount = taken.droppedAgentCount))
        return settled != mine
      }
    }
  }

  fun update(change: (NotifySettings) -> NotifySettings) = updateAll { it.copy(notify = change(it.notify)) }

  /** [change], then [save]. */
  fun updateAll(how: (SettingsValues) -> SettingsValues) {
    change(how)
    save()
  }

  /**
   * Store or remove the GitHub board choice for [projectPath] (#92).
   * When the choice actually changed or was removed, [onChanged] is called (to revoke project issue grants).
   */
  fun setProjectBoard(
    projectPath: String,
    choice: j3.talk.ProjectBoardChoice?,
    onChanged: (String) -> Unit,
  ) {
    var didChange = false
    updateAll { current ->
      val prev = current.projectBoards[projectPath]
      if (prev == choice) {
        current
      }
      else {
        didChange = true
        val next = if (choice == null) current.projectBoards - projectPath else current.projectBoards + (projectPath to choice)
        current.copy(projectBoards = next)
      }
    }
    if (didChange) onChanged(projectPath)
  }
}

/** The field an earlier j3 wrote the names of the agents it took out into. It is never written, and leaves the file at the next write. */
private const val DROPPED_NAMES = "droppedAgents"
private const val SUGGESTS = "suggestNextMessage"
private const val ADAPTERS = "adapterFetch"

/** The switches that are on by default and send or fetch something: a no to them that cannot be read counts as one. */
private val ASKS_FIRST = listOf(SUGGESTS, ADAPTERS)
private const val REVIEWER_FOR_ALL = "reviewerAgent"
private const val DROPPED_COUNT = "droppedAgentCount"

/** Where a [file] that cannot be read is put first. */
private fun asideOf(file: Path): Path = file.resolveSibling(file.fileName.toString() + ".bad")

/** Moves [file] to `<name>.bad`, or to `<name>.bad.1` and so on when that name is taken. */
private fun moveAside(file: Path) {
  var target = asideOf(file)
  var n = 0
  while (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) target = file.resolveSibling(file.fileName.toString() + ".bad.${++n}")
  Files.move(file, target)
}
