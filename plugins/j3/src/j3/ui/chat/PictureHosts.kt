package j3.ui.chat

import j3.J3Paths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The hosts whose pictures are fetched without asking, per project: what `Always from <host>` remembers. Kept in
 * j3's home ([file]), not in the repository: an agent that writes the repository cannot add a host.
 */
class PictureHosts(private val file: Path = J3Paths.home().resolve("picture-hosts.json")) {
  private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
  private val _changes = MutableStateFlow<Map<String, List<String>>?>(null)

  /** Every project's hosts as last read or written; null before the first read. */
  val changes: StateFlow<Map<String, List<String>>?> = _changes

  /** The hosts of [project], in small letters. Reads the disk the first time. */
  @Synchronized
  fun hosts(project: String): Set<String> = all()[project].orEmpty().toSet()

  /** Every project that has hosts, with its hosts in the order they were added. */
  @Synchronized
  fun all(): Map<String, List<String>> = _changes.value ?: read().also { _changes.value = it }

  /** Remembers [host] for [project]. A host that is no host ([pictureHost]) is not kept. */
  @Synchronized
  fun remember(project: String, host: String) {
    val name = host.trim().lowercase()
    if (!pictureHost(name)) return
    val now = all().toMutableMap()
    val list = now[project].orEmpty()
    if (name in list) return
    now[project] = list + name
    write(now)
  }

  /** Forgets [host] for [project]. */
  @Synchronized
  fun forget(project: String, host: String) {
    val now = all().toMutableMap()
    val list = now[project].orEmpty() - host
    if (list.isEmpty()) now.remove(project) else now[project] = list
    write(now)
  }

  private fun read(): Map<String, List<String>> = try {
    if (!Files.isRegularFile(file)) emptyMap()
    else Json.decodeFromString(serializer, Files.readString(file)).mapValues { (_, hosts) -> hosts.filter(::pictureHost).distinct() }.filterValues { it.isNotEmpty() }
  }
  catch (e: Exception) {
    // An unreadable file remembers nothing: asking again is the safe direction.
    emptyMap()
  }

  private fun write(all: Map<String, List<String>>) {
    Files.createDirectories(file.parent)
    val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
    Files.writeString(temp, Json.encodeToString(serializer, all))
    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    _changes.value = all
  }

  companion object {
    /** The hosts of the j3 home. */
    val shared: PictureHosts by lazy { PictureHosts() }
  }
}
