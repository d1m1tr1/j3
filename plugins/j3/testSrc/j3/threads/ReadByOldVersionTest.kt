package j3.threads

import j3.withTempHome
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** A thread that this version wrote is read by 0.1.8, which the user can go back to. */
@OptIn(ExperimentalSerializationApi::class)
class ReadByOldVersionTest {
  // The durable messages as 0.1.8 has them. Do not change them.
  @Serializable
  private enum class OldState { WRITTEN, WAITING, HANDED_OVER }

  @Serializable
  private enum class OldKind { USER_PRESSED, AUTO_CONTINUATION, PASSIVE_NOTE }

  @Serializable
  private data class OldMessage(
    val id: String, val text: String, val kind: OldKind, val state: OldState = OldState.WRITTEN, val createdAt: Long = 0L,
    val deliveredCount: Int = 0, val sourceKey: String? = null, val tries: Int = 0, val held: Boolean = false,
  )

  @Serializable
  private data class OldThread(val id: String, val title: String, val durableMessages: List<OldMessage> = emptyList())

  // As the store of 0.1.8 reads.
  private val oldJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
  }

  @Test
  fun `a wake-up of this version is an automatic continuation for 0_1_8`() = withTempHome {
    val store = ThreadStore()
    val id = store.create("/repo", "replay", null, "First").id
    val wake = DurableMessage("run-r1", "The tests ended.", DurableKind.AUTO_CONTINUATION, createdAt = 3, runId = "r1")
    store.update(id) { scheduleDurableMessage(it, wake).thread }
    val file = store.notesFile(id).resolveSibling("thread.json")
    val old = oldJson.decodeFromString(OldThread.serializer(), Files.readString(file))
    assertEquals(OldMessage("run-r1", "The tests ended.", OldKind.AUTO_CONTINUATION, OldState.WAITING, createdAt = 3), old.durableMessages.single())
    assertEquals("r1", ThreadStore().get(id)!!.durableMessages.single().runId)
  }

  @Test
  fun `no enum that 0_1_8 reads has a new value`() {
    val now = sortedMapOf<String, List<String>>()
    collect(J3Thread.serializer().descriptor, now, HashSet())
    collect(TranscriptItem.serializer().descriptor, now, HashSet())
    val old = checkNotNull(javaClass.getResourceAsStream("/j3/enums-0.1.8.txt")) { "The list is missing. Now: ${lines(now)}" }.bufferedReader().readLines()
      .filter { it.isNotBlank() }.associate { line -> line.substringBefore('=') to line.substringAfter('=').split(',') }
    for ((name, values) in old) assertEquals(values, now[name], "$name is read by 0.1.8. Use a new field with a default in place of a new value.")
  }

  private fun lines(enums: Map<String, List<String>>) = enums.entries.joinToString("\n") { "${it.key}=${it.value.joinToString(",")}" }

  /** The enums in [descriptor], by name, with their values. */
  private fun collect(descriptor: SerialDescriptor, into: MutableMap<String, List<String>>, seen: MutableSet<String>) {
    if (descriptor.kind == SerialKind.ENUM) {
      into[descriptor.serialName.removeSuffix("?")] = (0 until descriptor.elementsCount).map(descriptor::getElementName)
      return
    }
    // A list has one name for each sort of element: only classes are remembered.
    val named = descriptor.kind is PolymorphicKind || descriptor.kind == kotlinx.serialization.descriptors.StructureKind.CLASS
    if (named && !seen.add(descriptor.serialName.removeSuffix("?"))) return
    for (index in 0 until descriptor.elementsCount) collect(descriptor.getElementDescriptor(index), into, seen)
  }
}
