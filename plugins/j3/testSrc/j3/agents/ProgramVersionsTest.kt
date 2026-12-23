package j3.agents

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The version of the installed program, and the lowest accepted one (#90). */
class ProgramVersionsTest {
  private val day = 24 * 3_600_000L
  private var time = 1_000_000L
  private var says: String? = "2.1.352"
  private var reads = 0
  private val versions = ProgramVersions({ reads++; says }, { time })

  private fun program(agentId: String = "claude", size: Long = 10, modified: Long = 1, script: Boolean = false) =
    InstalledProgram(agentId, "/x/$agentId", "/x/$agentId", FileMark("/x/$agentId", size, modified), false, script)

  private fun minimum(id: String) = AGENT_CATALOG.first { it.id == id }.minVersion

  @Test
  fun `2_1_326 is too old, 2_1_327 and 2_1_400 are accepted`() {
    assertEquals(listOf(false, true, true, true), listOf("2.1.326", "2.1.327", "2.1.400", "3.0").map { accepted(it, minimum("claude")) })
  }

  @Test
  fun `0_165_0 is too old for Codex, 0_166_0 is accepted`() {
    assertEquals(listOf(false, true), listOf("0.165.0", "0.166.0").map { accepted(it, minimum("codex")) })
  }

  @Test
  fun `2_1_327-beta is too old`() {
    assertFalse(accepted("2.1.327-beta", "2.1.327"))
    assertTrue(accepted("2.1.328-beta", "2.1.327"))
  }

  @Test
  fun `an unreadable version is accepted`() {
    for (word in listOf(null, "", "latest", "99999999999999999999.1", "1.".repeat(1_000_000))) assertTrue(accepted(word, "2.1.327"), word?.take(30))
    assertTrue(accepted("0.1", null))
  }

  @Test
  fun `versions without letters compare as before`() {
    assertTrue(accepted("0.10.0", "0.9"))
    assertFalse(accepted("0.3.1", "0.4"))
    assertTrue(accepted("0.4", "0.4.0"))
    assertTrue(accepted("v2.1", "2.0.9"))
    assertFalse(accepted("2", "2.0.1"))
    assertTrue(accepted("2026.10.08", "2026.9.30"))
  }

  @Test
  fun `the same file is asked once`() = runBlocking {
    assertEquals(listOf("2.1.352", "2.1.352"), listOf(versions.of(program()), versions.of(program())))
    assertEquals(1, reads)
  }

  @Test
  fun `a changed file is asked again`() = runBlocking {
    versions.of(program())
    says = "2.1.357"
    assertEquals("2.1.357", versions.of(program(modified = 2)))
    assertEquals("2.1.357", versions.of(program(size = 11)))
    assertEquals(3, reads)
  }

  @Test
  fun `a script is asked again after a day, a native program is not`() = runBlocking {
    val script = program(script = true)
    for (one in listOf(script, program("codex"))) versions.of(one)
    says = "2.1.357"
    time += day - 1
    versions.refreshIfDue(script)
    assertEquals("2.1.352", versions.of(script))
    time += 1
    for (one in listOf(script, program("codex"))) versions.refreshIfDue(one)
    assertEquals(listOf("2.1.357", "2.1.352"), listOf(script, program("codex")).map { versions.of(it) })
    assertEquals(3, reads)
    // The day begins anew.
    versions.refreshIfDue(script)
    assertEquals(3, reads)
  }

  @Test
  fun `a daily read that says nothing keeps the version, and is not made again on that day`() = runBlocking {
    val script = program(script = true)
    versions.of(script)
    says = null
    time += day
    versions.refreshIfDue(script)
    versions.refreshIfDue(script)
    assertEquals("2.1.352", versions.of(script))
    assertEquals(2, reads)
  }

  @Test
  fun `a clock that was set back does not put the daily read off`() = runBlocking {
    val script = program(script = true)
    versions.of(script)
    time -= 10 * day
    says = "2.1.357"
    versions.refreshIfDue(script)
    assertEquals("2.1.357", versions.of(script))
  }

  @Test
  fun `forget asks again, and what the owner of an update read is kept`() = runBlocking {
    versions.of(program())
    says = "2.1.357"
    versions.forget("claude")
    assertEquals("2.1.357", versions.of(program()))
    versions.put(program(), "2.1.358")
    assertEquals("2.1.358", versions.of(program()))
    versions.put(program(), null)
    assertEquals("2.1.357", versions.of(program()))
    assertEquals(3, reads)
  }

  @Test
  fun `two asks at once start one program`() = runBlocking {
    val go = CompletableDeferred<Unit>()
    var started = 0
    val slow = ProgramVersions({ started++; go.await(); "2.1.352" }, { time })
    val asks = List(2) { async { slow.of(program()) } }
    repeat(20) { yield() }
    go.complete(Unit)
    assertEquals(listOf("2.1.352", "2.1.352"), asks.map { it.await() })
    assertEquals(1, started)
  }

  @Test
  fun `a message does not wait for the daily read, and a read that an update overtook is not kept`() = runBlocking {
    val script = program(script = true)
    val go = CompletableDeferred<Unit>()
    var held = false
    val slow = ProgramVersions({ if (held) go.await(); "2.1.352" }, { time })
    slow.of(script)
    held = true
    time += day
    val refresh = launch { slow.refreshIfDue(script) }
    repeat(20) { yield() }
    assertEquals("2.1.352", withTimeout(5_000) { slow.of(script) })
    slow.put(script, "2.1.357")
    go.complete(Unit)
    refresh.join()
    assertEquals("2.1.357", slow.of(script))
  }

  @Test
  fun `an update that ends between the look at the day and the read is not written over`() = runBlocking {
    val script = program(script = true)
    lateinit var kept: ProgramVersions
    // The day is looked at twice: before the read of another caller is waited for, and after.
    var looks = 0
    kept = ProgramVersions({ "2.1.352" }, { if (--looks == 0) kept.put(script, "2.1.357"); time })
    kept.of(script)
    time += day
    looks = 2
    kept.refreshIfDue(script)
    assertEquals("2.1.357", kept.of(script))
  }

  @Test
  fun `a read that waited while an update ended does not take the place of the new version`() = runBlocking {
    val go = CompletableDeferred<Unit>()
    var read = 0
    // The first read gives nothing, so the second caller reads again: the old file, after the update.
    val slow = ProgramVersions({ if (read++ == 0) { go.await(); null } else "2.1.352" }, { time })
    val asks = List(2) { async { slow.of(program(modified = 1)) } }
    repeat(20) { yield() }
    slow.put(program(modified = 2), "2.1.357")
    go.complete(Unit)
    asks.forEach { it.await() }
    assertEquals("2.1.357", slow.of(program(modified = 2)))
    assertEquals(2, read)
  }

  @Test
  fun `the version is that of the file which an adapter is given`(@TempDir dir: Path) = runBlocking {
    val link = fakeCli(dir.resolve("a"), "claude", "2.1.400")
    val given = fakeCli(dir.resolve("b"), "claude", "2.1.290")
    val found = InstalledProgram("claude", link.toString(), given.toString(), FileMark(given.toString(), 1, 1), located = false, script = false)
    assertEquals("2.1.290", readVersion(found, mapOf("PATH" to "/usr/bin")))
  }

  @Test
  fun `a program that does not answer in time gives null, and is asked again at the next start`(@TempDir dir: Path) = runBlocking {
    says = null
    assertNull(versions.of(program()))
    says = "2.1.352"
    assertEquals("2.1.352", versions.of(program()))
    assertEquals(5_000L, VERSION_LIMIT_MS)

    val file = fakeCli(dir, "claude", "2.1.352")
    val env = mapOf("PATH" to "$dir")
    val found = (findProgram("claude", env, null) as ProgramFound.There).program
    assertEquals("2.1.352", readVersion(found, env))
    assertEquals(listOf("--version CODEX_PATH= CLAUDE_CODE_EXECUTABLE=$file"), fakeCalls(dir, "claude"))
    Files.writeString(file, "#!/bin/sh\nexec /bin/sleep 30\n")
    val began = System.nanoTime()
    assertNull(readVersion(found, env, limitMs = 300))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 10_000)
  }

  @Test
  fun `of two reads the one that began later is kept, whichever ends first`() = kotlinx.coroutines.runBlocking {
    val program = InstalledProgram("codex", "/x/codex", "/x/codex", FileMark("/x/codex", 1, 1), located = false, script = true)
    val slow = kotlinx.coroutines.CompletableDeferred<String>()
    val started = kotlinx.coroutines.CompletableDeferred<Unit>()
    val versions = ProgramVersions({ started.complete(Unit); slow.await() }, { 0 })
    val first = versions.begin()
    val old = launchedOf(versions, program)
    started.await()
    val later = versions.begin()
    slow.complete("0.160.0")
    assertEquals("0.160.0", old.await())
    versions.put(program, "0.179.0", began = later)
    assertEquals("0.179.0", versions.of(program))
    versions.put(program, "0.150.0", began = first)
    assertEquals("0.179.0", versions.of(program))
  }

  @Test
  fun `a read that began later is kept also when the one before it ended while it ran`() = kotlinx.coroutines.runBlocking {
    val program = InstalledProgram("claude", "/x/claude", "/x/claude", FileMark("/x/claude", 1, 1), located = false, script = true)
    val slow = kotlinx.coroutines.CompletableDeferred<String>()
    val started = kotlinx.coroutines.CompletableDeferred<Unit>()
    val versions = ProgramVersions({ started.complete(Unit); slow.await() }, { 0 })
    val row = versions.begin()
    val later = launchedOf(versions, program)
    started.await()
    versions.put(program, "2.1.352", began = row)
    slow.complete("2.1.357")
    assertEquals("2.1.357", later.await())
    assertEquals("2.1.357", versions.of(program))
  }

  private fun kotlinx.coroutines.CoroutineScope.launchedOf(versions: ProgramVersions, program: InstalledProgram) =
    async(kotlinx.coroutines.Dispatchers.Default) { versions.of(program) }
}
