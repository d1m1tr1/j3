package j3.agents

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import j3.threads.HomeGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/*
 * When j3 last looked for a new version of each agent, and what it was told (spec 2026-12-23, "What is stored"). The file is
 * `{"version":1,"agents":{"<id>":{"askedAt":…,"address":…,"newest":…,"hidden":…}}}`. It names no path of a program and no account.
 */

private val LOG = logger<AgentLooks>()

/** How often a message can cause a look for its agent. */
const val LOOK_EVERY_MS: Long = 24 * 60 * 60 * 1000L

private const val FILE_VERSION = 1L
private const val FILE_MAX = 1 shl 20

/** The last look for one agent: when it was noted ([askedAt]), the [address] that answered, the version it named ([newest]), and the version that the user [hidden]. */
data class AgentLook(val askedAt: Long? = null, val address: String? = null, val newest: String? = null, val hidden: String? = null)

/**
 * The looks of all agents, kept in [file]. The app has one of these: it reads the file once, and every change is made and written
 * under one lock. It reads and writes a small file: not for the UI thread. [owned] throws when another j3 has the home.
 */
class AgentLooks(
  private val file: Path = J3Paths.home().resolve("agent-versions.json"), private val now: () -> Long = System::currentTimeMillis,
  private val owned: () -> Unit = HomeGuard::ensureOwned,
) {
  private enum class State {
    GOOD,

    /** Not a file of this kind: it is kept aside before the first write. */
    BROKEN,

    /** Of a newer j3, or it could not be read now: it is never written over. */
    KEPT,
  }

  private val lock = Any()
  private var state = State.GOOD

  /** The whole file, with what this j3 does not know. Under [lock]. */
  private var root = JsonObject(emptyMap())

  /** Something here is not on the disk, because a write failed. Under [lock]. */
  private var unwritten = false

  private val _all = MutableStateFlow<Map<String, AgentLook>>(emptyMap())

  /** By agent id. */
  val all: StateFlow<Map<String, AgentLook>> = _all

  init {
    synchronized(lock) { read() }
  }

  /**
   * Notes on the disk that [agentId] is looked for now; the caller asks its place only after a true. For a [message] it is false
   * when the last look is under a day old, whatever came of it, and when it cannot be noted: the day would not hold after a new
   * start of j3. For the settings, where the user asked, it is always true.
   */
  suspend fun reserve(agentId: String, message: Boolean): Boolean = withContext(Dispatchers.IO) {
    synchronized(lock) {
      val at = now()
      val last = _all.value[agentId]?.askedAt
      if (message && last != null) {
        // The clock was set back since: the day begins now. It is written, so that this happens once.
        if (last > at) {
          change(agentId) { it.copy(askedAt = at) }
          return@withContext false
        }
        if (at - last < LOOK_EVERY_MS) return@withContext false
      }
      val before = Triple(root, _all.value, unwritten)
      val written = change(agentId) { it.copy(askedAt = at) }
      if (message && !written) {
        root = before.first
        _all.value = before.second
        unwritten = before.third
      }
      written || !message
    }
  }

  /** The place at [address] was asked for [agentId] and named the version [newest]. Null: it named none, and what the same address said before stays. */
  fun answered(agentId: String, address: String, newest: String?) {
    synchronized(lock) { change(agentId) { it.copy(address = address, newest = newest ?: it.newest.takeIf { _ -> it.address == address }) } }
  }

  /** The user does not want to hear of [version] of [agentId] any more. A higher one that was hidden stays: of two presses the later one can be written first. */
  fun hide(agentId: String, version: String) {
    synchronized(lock) { change(agentId) { look -> if (look.hidden?.let { compareVersions(version, it) }?.let { it < 0 } == true) look else look.copy(hidden = version) } }
  }

  /** The switch went off: the addresses and versions go. The times stay, so that off and on again gives no second look, and so does what was hidden. */
  fun forgetAnswers() {
    synchronized(lock) { change(_all.value.keys) { it.copy(address = null, newest = null) } }
  }

  private fun change(agentId: String, how: (AgentLook) -> AgentLook): Boolean = change(setOf(agentId), how)

  /** Changes the looks of [agentIds] here and on the disk. False when the disk did not take it. Under [lock]. */
  private fun change(agentIds: Set<String>, how: (AgentLook) -> AgentLook): Boolean {
    val made = _all.value + agentIds.associateWith { how(_all.value[it] ?: AgentLook()) }
    if (made == _all.value && !unwritten) return state != State.KEPT
    val agents = (root["agents"] as? JsonObject).orEmpty()
    root = JsonObject(root + ("version" to JsonPrimitive(FILE_VERSION)) + ("agents" to JsonObject(agents + agentIds.associateWith { entry(agents[it], made.getValue(it)) })))
    _all.value = made
    return write().also { unwritten = !it }
  }

  /** [look] as the file has it, with what [before] had and this j3 does not know. */
  private fun entry(before: JsonElement?, look: AgentLook): JsonObject {
    val known = mapOf("askedAt" to look.askedAt?.let(::JsonPrimitive), "address" to look.address?.let(::JsonPrimitive), "newest" to look.newest?.let(::JsonPrimitive), "hidden" to look.hidden?.let(::JsonPrimitive))
    return JsonObject((before as? JsonObject).orEmpty() - known.keys + known.mapNotNull { (name, value) -> value?.let { name to it } })
  }

  private fun write(): Boolean {
    if (state == State.KEPT) return false
    return try {
      owned()
      Files.createDirectories(file.parent)
      if (state == State.BROKEN) Files.move(file, file.resolveSibling("${file.fileName}.broken"), StandardCopyOption.REPLACE_EXISTING)
      state = State.GOOD
      val temp = Files.createTempFile(file.parent, "agent-versions", ".tmp")
      try {
        Files.writeString(temp, root.toString())
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      }
      finally {
        Files.deleteIfExists(temp)
      }
      true
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("j3: the last look for new versions of agents was not written (${e.javaClass.simpleName})")
      false
    }
  }

  private fun read() {
    val text = try {
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return
      if (Files.size(file) > FILE_MAX) throw IOException("too long")
      Files.readAllBytes(file).decodeToString()
    }
    catch (e: IOException) {
      LOG.warn("j3: the last look for new versions of agents was not read (${e.javaClass.simpleName})")
      state = State.KEPT
      return
    }
    val whole = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: IllegalArgumentException) { null }
    val version = (whole?.get("version") as? JsonPrimitive)?.longOrNull
    val agents = whole?.get("agents") as? JsonObject
    if (version == null || version < FILE_VERSION || (agents == null && version == FILE_VERSION)) {
      state = State.BROKEN
      return
    }
    if (version > FILE_VERSION) state = State.KEPT
    root = whole
    _all.value = agents.orEmpty().mapNotNull { (id, each) -> (each as? JsonObject)?.let { id to look(it) } }.toMap()
  }

  private fun look(fields: JsonObject): AgentLook {
    fun text(name: String) = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    return AgentLook((fields["askedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull, text("address"), text("newest"), text("hidden"))
  }
}
