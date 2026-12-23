package j3.agents

import j3.permissions.PermissionMode
import j3.J3Paths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * What an agent listed when one of its sessions last started: its models and its effort levels, by id and name.
 * [current] is the model the agent chose itself then. [dropped] are the models that left its list, with their names.
 */
data class Known(val models: List<ModelChoice>, val efforts: List<ModelChoice>, val current: String? = null, val dropped: List<ModelChoice> = emptyList(),
                 /** The effort level the agent chose itself then. */ val currentEffort: String? = null)

/** The last check of an agent's models ([j3.agents.ModelCheck]): when, with which version of the agent and of its [adapter], and whether it listed no model. */
data class ModelCheckMark(val at: Long, val version: String?, val listedNone: Boolean, val adapter: String? = null)

/**
 * What each agent listed the last time it ran, for the picker of a thread whose agent has not started. One entry
 * per agent. The file `agent-models.json` holds ids and names of models and effort levels, and the names of j3's modes. The
 * entry of an agent the user added is good only for the command it was listed with, and is dropped when the
 * command changes. The command itself is never written, since a command can hold anything: the file keeps a
 * fingerprint of it. It reads and writes a small file: not for the UI thread.
 */
class KnownModels(private val file: Path = J3Paths.home().resolve("agent-models.json")) {
  @Serializable
  private data class Choice(val id: String, val label: String)

  /**
   * Of a built-in agent: its lists, its own model ([current]), the models that left its list ([dropped], newest first),
   * its last check ([checkedAt], [checkedVersion], [checkedAdapter], [checkedNone]), and the [modes] of [keepModes].
   */
  @Serializable
  private data class Entry(
    val models: List<Choice> = emptyList(), val efforts: List<Choice> = emptyList(), val current: String? = null, val dropped: List<Choice> = emptyList(),
    val checkedAt: Long? = null, val checkedVersion: String? = null, val checkedNone: Boolean = false, val checkedAdapter: String? = null,
    val modes: List<String>? = null, val effort: String? = null,
  )

  /** Of an agent the user added: which command it listed this with ([command], a fingerprint and no word of the command), and the list. */
  @Serializable
  private data class CustomEntry(val command: String, val models: List<Choice> = emptyList(), val efforts: List<Choice> = emptyList(), val modes: List<String>? = null, val effort: String? = null)

  @Serializable
  private data class Kept(val agents: Map<String, Entry> = emptyMap(), val custom: Map<String, CustomEntry> = emptyMap())

  private fun known(models: List<Choice>, efforts: List<Choice>, current: String? = null, dropped: List<Choice> = emptyList(), effort: String? = null) =
    Known(plain(models.map { ModelChoice(it.id, it.label) }), plain(efforts.map { ModelChoice(it.id, it.label) }), current?.takeIf { it.isNotBlank() && it.length <= MAX_CHARS },
          plain(dropped.map { ModelChoice(it.id, it.label) }), effort?.takeIf { it.isNotBlank() && it.length <= MAX_CHARS })

  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()

  /** Of the built-in agents, by id: the models they listed in this run, in the order listed. Never written. Under [lock]. */
  private val seenThisRun = HashMap<String, List<ModelChoice>>()

  /** Of the agents the user added, by id: the command each was listed with, and what it listed. */
  private val ofCommands = HashMap<String, Pair<List<String>, Known>>()

  /** Keeps what the agent [agentId] listed. [command] is the command of an agent the user added; null for a built-in agent. */
  fun put(agentId: String, command: List<String>?, models: List<ModelChoice>, efforts: List<ModelChoice>, current: String? = null, currentEffort: String? = null) {
    val listed = Known(plain(models), plain(efforts))
    synchronized(lock) {
      // A file that is no list of this kind is no entries: it is replaced whole. One that cannot be read now is left as it is.
      val kept = readForWrite() ?: return
      if (command != null) {
        // Kept for the next run too, under the fingerprint of the command: a list of another command takes its place.
        val same = kept.custom[agentId]?.takeIf { it.command == fingerprint(command) }
        // An effort that is not named stays while the agent still lists it.
        val effort = effortKept(currentEffort, same?.effort, listed.efforts)
        val known = listed.copy(currentEffort = effort)
        ofCommands[agentId] = command.toList() to known
        val entry = CustomEntry(fingerprint(command), known.models.map { Choice(it.id, it.label) }, known.efforts.map { Choice(it.id, it.label) }, same?.modes, effort)
        if (kept.custom[agentId] != entry) write(kept.copy(custom = kept.custom + (agentId to entry)))
        // A file that an earlier version wrote for others to read too is the user's alone from here on.
        else ownerOnly(file)
        return
      }
      keep(kept, agentId, listed.models, listed.efforts, current, currentEffort, mergeSeen = false)
    }
  }

  /**
   * Keeps which of j3's [modes] a session of the agent [agentId] had an equivalent of. It is for an agent whose modes
   * are known from its sessions alone. j3's own words are kept, and no id of the agent's. [command] is as in [put].
   */
  fun keepModes(agentId: String, command: List<String>?, modes: Set<PermissionMode>) {
    synchronized(lock) {
      val kept = readForWrite() ?: return
      val names = modes.sorted().map { it.name }
      if (command == null) {
        val entry = (kept.agents[agentId] ?: Entry()).copy(modes = names)
        if (entry != kept.agents[agentId]) write(kept.copy(agents = kept.agents + (agentId to entry)))
        return
      }
      val entry = (kept.custom[agentId]?.takeIf { it.command == fingerprint(command) } ?: CustomEntry(fingerprint(command))).copy(modes = names)
      if (entry != kept.custom[agentId]) write(kept.copy(custom = kept.custom + (agentId to entry)))
    }
  }

  /** What [keepModes] kept last for [agentId]; null when no session of it with this [command] said its modes. */
  fun modesOf(agentId: String, command: List<String>?): Set<PermissionMode>? = synchronized(lock) {
    val kept = read() ?: return null
    val names = if (command == null) kept.agents[agentId]?.modes else kept.custom[agentId]?.takeIf { it.command == fingerprint(command) }?.modes
    names?.mapNotNullTo(LinkedHashSet()) { name -> PermissionMode.entries.firstOrNull { it.name == name } }
  }

  /** Of [models], the rows that can be kept: ids and names in the limits of the file. No row means nothing to keep. */
  fun keepable(models: List<ModelChoice>): List<ModelChoice> = plain(models)

  /**
   * Keeps the models that a check by command listed for the built-in agent [agentId] (Antigravity's `agy models`).
   * The efforts and the agent's own model that are kept stay. A list shorter than the rows seen in this run keeps those rows too.
   * True when the list was shorter: the caller asks again sooner. A list with no row that can be kept is not
   * learned: nothing is written, and the result is false.
   */
  fun putListed(agentId: String, models: List<ModelChoice>): Boolean = synchronized(lock) {
    val listed = plain(models)
    if (listed.isEmpty()) return false
    // Short against the rows seen, whether or not the file can be written: the caller asks again sooner either way.
    val shorter = listed.size < seenThisRun[agentId].orEmpty().size
    val kept = readForWrite() ?: return shorter
    keep(kept, agentId, listed, null, null, null, mergeSeen = true)
  }

  /**
   * Writes the list of the built-in agent [agentId]. [efforts] null keeps the efforts that are kept. With [mergeSeen], a list
   * shorter than the rows seen in this run is joined with them. The result is what is seen in this run from now. True when
   * the list was shorter. Under the lock.
   */
  private fun keep(kept: Kept, agentId: String, models: List<ModelChoice>, efforts: List<ModelChoice>?, current: String?, currentEffort: String?, mergeSeen: Boolean): Boolean {
    val seen = seenThisRun[agentId].orEmpty()
    val shorter = mergeSeen && models.size < seen.size
    val listed = if (shorter) plain(models + seen.filter { row -> models.none { it.id == row.id } }) else models
    seenThisRun[agentId] = listed
    val before = kept.agents[agentId]
    val ids = listed.map { it.id }.toSet()
    // The names of the models that left the list: a pick of one is named, not shown as an id.
    val left = before?.models.orEmpty().filter { it.id !in ids }
    val dropped = (left + before?.dropped.orEmpty()).filter { it.id !in ids }.distinctBy { it.id }.take(MAX_DROPPED)
    val entry = (before ?: Entry()).copy(models = listed.map { Choice(it.id, it.label) }, efforts = efforts?.map { Choice(it.id, it.label) } ?: before?.efforts.orEmpty(),
                                         current = current ?: before?.current?.takeIf { it in ids }, dropped = dropped,
                                         effort = effortKept(currentEffort, before?.effort, efforts ?: before?.efforts.orEmpty().map { ModelChoice(it.id, it.label) }))
    // Unchanged: nothing to write, but a file that others could read is the user's alone from here on, as above.
    if (before == entry) ownerOnly(file) else write(kept.copy(agents = kept.agents + (agentId to entry)))
    return shorter
  }

  /** The effort that is kept: the one [named], or the one [before] while it is one of [efforts]. */
  private fun effortKept(named: String?, before: String?, efforts: List<ModelChoice>): String? = named ?: before?.takeIf { id -> efforts.any { it.id == id } }

  /** Notes a check of the models of the built-in agent [agentId] at [at], with its [version] and the one of its [adapter], and whether it [listedNone]. */
  fun checked(agentId: String, at: Long, version: String?, listedNone: Boolean, adapter: String? = null) {
    synchronized(lock) {
      val kept = readForWrite() ?: return
      val entry = (kept.agents[agentId] ?: Entry()).copy(checkedAt = at, checkedVersion = version?.take(MAX_CHARS), checkedAdapter = adapter, checkedNone = listedNone)
      write(kept.copy(agents = kept.agents + (agentId to entry)))
    }
  }

  /** The last check of the models of [agentId]; null when there was none or the file cannot be read. */
  fun lastCheck(agentId: String): ModelCheckMark? = synchronized(lock) {
    read()?.agents?.get(agentId)?.let { entry -> entry.checkedAt?.let { ModelCheckMark(it, entry.checkedVersion, entry.checkedNone, entry.checkedAdapter) } }
  }

  /** What [agentId] listed last; null when nothing is kept, the file cannot be read, or [command] is not the one it was listed with. */
  fun of(agentId: String, command: List<String>?): Known? = synchronized(lock) {
    val known = if (command != null) ofCommands[agentId]?.takeIf { it.first == command }?.second ?: keptOfCommand(agentId, command)
                else read()?.agents?.get(agentId)?.let { entry -> known(entry.models, entry.efforts, entry.current, entry.dropped, entry.effort) }
    // An empty list is kept while it names models that left it: a pick of one is still named.
    known?.takeIf { it.models.isNotEmpty() || it.efforts.isNotEmpty() || it.dropped.isNotEmpty() }
  }

  /**
   * What the file keeps for the agent [agentId] that the user added, when it was listed with [command]. A list of
   * another command is dropped from the file: the command changed, and the list is not its. Under the lock.
   */
  private fun keptOfCommand(agentId: String, command: List<String>): Known? {
    val kept = read() ?: return null
    val entry = kept.custom[agentId] ?: return null
    if (entry.command == fingerprint(command)) return known(entry.models, entry.efforts, effort = entry.effort)
    write(kept.copy(custom = kept.custom - agentId))
    ofCommands.remove(agentId)
    return null
  }

  /** The file as it is; null when there is none, it is no plain file, it is too large, or it cannot be read. */
  private fun read(): Kept? = try {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) null
    // Opened once, as what it is then: a link put in its place is not followed, and no more than the limit is read.
    else Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_BYTES + 1) }.takeIf { it.size <= MAX_BYTES }
      ?.let { json.decodeFromString(Kept.serializer(), it.decodeToString()) }
  }
  catch (_: Exception) {
    null
  }

  /**
   * The file as it is, before a write: no entries when there is none, or when it is no list of this kind (too large,
   * or not its form). Null when it is there but cannot be read now: then nothing is written over it.
   */
  private fun readForWrite(): Kept? {
    val bytes = try {
      // Only a file known to be absent is none: one whose state cannot be read now is not written over.
      val attributes = try {
        Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      }
      catch (_: java.nio.file.NoSuchFileException) {
        return Kept()
      }
      if (!attributes.isRegularFile) return Kept()
      Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_BYTES + 1) }
    }
    catch (_: java.io.IOException) {
      return null
    }
    if (bytes.size > MAX_BYTES) return Kept()
    return try { json.decodeFromString(Kept.serializer(), bytes.decodeToString()) } catch (_: Exception) { Kept() }
  }

  /** Written beside the file and moved into its place: the whole file is replaced, and what stood at its place is not written through. */
  private fun write(kept: Kept) {
    val text = json.encodeToString(Kept.serializer(), kept)
    // A file over the limit is read as none, and the next write would then drop what every agent has in it.
    if (text.toByteArray().size > MAX_BYTES) return
    try {
      Files.createDirectories(file.parent)
      val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
      Files.deleteIfExists(temp)
      // The user's alone to read, as the file that holds the commands is: the fingerprint of a command says no more to anybody else than that file does.
      try {
        Files.createFile(temp, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")))
      }
      catch (_: UnsupportedOperationException) {
        // A disk that knows no such permissions: the file is written as that disk writes files.
        Files.createFile(temp)
      }
      Files.writeString(temp, text, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    catch (_: java.io.IOException) {
      // A disk that refuses: the picker says the list comes once the agent has started.
    }
  }

  /** Makes [path] readable and writable by the user alone, where the disk knows such permissions. A link is not followed. */
  private fun ownerOnly(path: Path) {
    try {
      if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    }
    catch (_: Exception) {
    }
  }

  internal companion object {
    /** Which command [command] is, as a number: the same for the same words, and nothing of them can be read from it. */
    fun fingerprint(command: List<String>): String =
      java.security.MessageDigest.getInstance("SHA-256").digest(command.joinToString("\u0000") { "${it.length}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }

    private const val MAX_CHOICES = 200
    private const val MAX_CHARS = 200
    private const val MAX_BYTES = 1_000_000

    /** How many models that left a list keep their names. */
    private const val MAX_DROPPED = 50

    /**
     * Ids and names as short plain text: one line each, no control character. A choice without an id, or with an id
     * too long to be one, is left out. What the file keeps of a list; an answer with no such row lists no model that can be kept.
     */
    internal fun plain(choices: List<ModelChoice>): List<ModelChoice> = choices.asSequence()
      .map { ModelChoice(it.id.trim(), it.label.replace(Regex("\\p{Cntrl}+"), " ").trim().take(MAX_CHARS)) }
      .filter { it.id.isNotEmpty() && it.id.length <= MAX_CHARS && it.id.none { c -> c.isISOControl() } }
      .take(MAX_CHOICES).toList()
  }
}

/** The full ID of a Claude model: its family, its version and, for some, a date (`claude-opus-5-6`). An ID with more, as `[1m]`, names something else. */
private val CLAUDE_ID = Regex("claude-([a-z]+)-([0-9]{1,2})(?:-([0-9]{1,2}))?(?:-[0-9]{8})?")

/**
 * The id of the row of [models] that the model [modelId] of the agent [agentId] is; [modelId] itself when no other row
 * is it. Claude Code lists its newest models by an alias with the name of the model (`opus`, "Opus 5.6") and takes the
 * full ID for that alias. The list does not give the full ID, so the name decides, and only a name of one row.
 */
fun listedModel(agentId: String, modelId: String?, models: List<ModelChoice>): String? {
  if (modelId == null || agentId != "claude" || models.any { it.id == modelId }) return modelId
  val (family, major, minor) = CLAUDE_ID.matchEntire(modelId)?.destructured ?: return modelId
  val name = "$family $major" + if (minor.isEmpty()) "" else ".$minor"
  return models.filter { it.label.equals(name, ignoreCase = true) }.singleOrNull()?.id ?: modelId
}
