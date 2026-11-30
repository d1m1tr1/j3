package j3.agents

import j3.J3Paths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** What an agent listed when one of its sessions last started: its models and its effort levels, by id and name. */
data class Known(val models: List<ModelChoice>, val efforts: List<ModelChoice>)

/**
 * What each agent listed the last time it ran, for the picker of a thread whose agent has not started. One entry
 * per agent. The file `agent-models.json` holds ids and names of models and effort levels and nothing else. The
 * entry of an agent the user added is good only for the command it was listed with. It is kept in memory for this
 * run and never written: a command can hold anything. It reads and writes a small file: not for the UI thread.
 */
class KnownModels(private val file: Path = J3Paths.home().resolve("agent-models.json")) {
  @Serializable
  private data class Choice(val id: String, val label: String)

  @Serializable
  private data class Entry(val models: List<Choice> = emptyList(), val efforts: List<Choice> = emptyList())

  @Serializable
  private data class Kept(val agents: Map<String, Entry> = emptyMap())

  private val json = Json { ignoreUnknownKeys = true }
  private val lock = Any()

  /** Of the agents the user added, by id: the command each was listed with, and what it listed. */
  private val ofCommands = HashMap<String, Pair<List<String>, Known>>()

  /** Keeps what the agent [agentId] listed. [command] is the command of an agent the user added; null for a built-in agent. */
  fun put(agentId: String, command: List<String>?, models: List<ModelChoice>, efforts: List<ModelChoice>) {
    val known = Known(plain(models), plain(efforts))
    synchronized(lock) {
      if (command != null) {
        ofCommands[agentId] = command.toList() to known
        return
      }
      // A file that cannot be read is no entries: it is replaced whole.
      val kept = read() ?: Kept()
      val entry = Entry(known.models.map { Choice(it.id, it.label) }, known.efforts.map { Choice(it.id, it.label) })
      if (kept.agents[agentId] == entry) return
      write(kept.copy(agents = kept.agents + (agentId to entry)))
    }
  }

  /** What [agentId] listed last; null when nothing is kept, the file cannot be read, or [command] is not the one it was listed with. */
  fun of(agentId: String, command: List<String>?): Known? = synchronized(lock) {
    val known = if (command != null) ofCommands[agentId]?.takeIf { it.first == command }?.second
                else read()?.agents?.get(agentId)?.let { entry -> Known(plain(entry.models.map { ModelChoice(it.id, it.label) }), plain(entry.efforts.map { ModelChoice(it.id, it.label) })) }
    known?.takeIf { it.models.isNotEmpty() || it.efforts.isNotEmpty() }
  }

  /** Ids and names as short plain text: one line each, no control character. A choice without an id, or with an id too long to be one, is left out. */
  private fun plain(choices: List<ModelChoice>): List<ModelChoice> = choices.asSequence()
    .map { ModelChoice(it.id.trim(), it.label.replace(Regex("\\p{Cntrl}+"), " ").trim().take(MAX_CHARS)) }
    .filter { it.id.isNotEmpty() && it.id.length <= MAX_CHARS && it.id.none { c -> c.isISOControl() } }
    .take(MAX_CHOICES).toList()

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

  /** Written beside the file and moved into its place: the whole file is replaced, and what stood at its place is not written through. */
  private fun write(kept: Kept) {
    try {
      Files.createDirectories(file.parent)
      val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
      Files.deleteIfExists(temp)
      Files.writeString(temp, json.encodeToString(Kept.serializer(), kept), java.nio.file.StandardOpenOption.CREATE_NEW)
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    catch (_: java.io.IOException) {
      // A disk that refuses: the picker says the list comes once the agent has started.
    }
  }

  private companion object {
    const val MAX_CHOICES = 200
    const val MAX_CHARS = 200
    const val MAX_BYTES = 1_000_000
  }
}
