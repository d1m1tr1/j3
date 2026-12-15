package j3.agents

import j3.agents.acp.startAgentProcess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.file.Path

class AcpProcessTest {
  @Test
  fun `a process that exits reports its code`() = agentTest { background ->
    val exit = CompletableDeferred<Int>()
    startAgentProcess(background, listOf("/bin/sh", "-c", "exit 3"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    assertEquals(3, exit.await())
  }

  @Test
  fun `ending the scope stops the process and its children`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    val note = folder.resolve("child.pid")
    // The shell starts a child and waits for it, the way the Claude adapter runs the claude program. The child writes its own process id.
    startAgentProcess(scope, listOf("/bin/sh", "-c", "/bin/sh -c 'echo \$\$ > \"$note\"; exec sleep 60' & wait"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(note) || java.nio.file.Files.readString(note).isBlank()) delay(20) }
    val child = ProcessHandle.of(java.nio.file.Files.readString(note).trim().toLong()).get()
    try {
      delay(200)
      assertEquals(true, child.isAlive, "the child process must exist before the scope ends, or this test proves nothing")
      scope.cancel()
      withTimeout(5_000) { exit.await() }
      delay(300)
      assertEquals(false, child.isAlive)
    }
    finally {
      child.destroyForcibly()
    }
  }

  @Test
  fun `ending the scope stops a helper that is no longer a child of the agent`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    val note = folder.resolve("helper.pid")
    // The helper is started by a shell that ends at once: the agent is not its parent, and it is still of the agent's group.
    startAgentProcess(scope, listOf("/bin/sh", "-c", "(/bin/sleep 60 & echo \$! > '$note'); cat"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(note) || java.nio.file.Files.readString(note).isBlank()) delay(20) }
    val helper = ProcessHandle.of(java.nio.file.Files.readString(note).trim().toLong()).get()
    try {
      delay(200)
      assertEquals(true, helper.isAlive, "the helper must run before the scope ends, or this test proves nothing")
      scope.cancel()
      withTimeout(5_000) { exit.await() }
      delay(500)
      assertEquals(false, helper.isAlive)
    }
    finally {
      helper.destroyForcibly()
    }
  }

  @Test
  fun `ending the scope stops a helper that the agent starts when it is asked to end`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    val note = folder.resolve("helper.pid")
    val ready = folder.resolve("ready")
    // Asked to end, the agent starts a helper and ends a moment later: the helper was not there when the agent's family was looked at.
    val script = "trap '/bin/sleep 60 & echo \$! > \"$note\"; /bin/sleep 0.3; exit 0' TERM; : > '$ready'; while :; do /bin/sleep 0.05; done"
    startAgentProcess(scope, listOf("/bin/sh", "-c", script), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(ready)) delay(20) }
    delay(200)
    scope.cancel()
    withTimeout(5_000) { exit.await() }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(note) || java.nio.file.Files.readString(note).isBlank()) delay(20) }
    val helper = ProcessHandle.of(java.nio.file.Files.readString(note).trim().toLong())
    try {
      withTimeout(8_000) { while (helper.map { it.isAlive }.orElse(false)) delay(50) }
    }
    finally {
      helper.ifPresent { it.destroyForcibly() }
    }
  }

  @Test
  fun `ending the scope stops what a helper starts after the agent has ended`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    val note = folder.resolve("late.pid")
    val ready = folder.resolve("ready")
    // The helper does not end when asked. Once the agent is gone it starts a process of its own.
    val helper = folder.resolve("helper.sh")
    java.nio.file.Files.writeString(helper, "#!/bin/sh\ntrap '' TERM\n: > '$ready'\nwhile kill -0 \$1 2>/dev/null; do /bin/sleep 0.05; done\n/bin/sleep 60 &\necho \$! > '$note'\nwait\n")
    helper.toFile().setExecutable(true)
    startAgentProcess(scope, listOf("/bin/sh", "-c", "'$helper' \$\$ & wait"), Path.of("/tmp"), emptyMap()) { exit.complete(it) }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(ready)) delay(20) }
    delay(200)
    scope.cancel()
    withTimeout(5_000) { exit.await() }
    withTimeout(5_000) { while (!java.nio.file.Files.exists(note) || java.nio.file.Files.readString(note).isBlank()) delay(20) }
    val late = ProcessHandle.of(java.nio.file.Files.readString(note).trim().toLong())
    try {
      withTimeout(8_000) { while (late.map { it.isAlive }.orElse(false)) delay(50) }
    }
    finally {
      late.ifPresent { it.destroyForcibly() }
      ProcessHandle.allProcesses().filter { it.info().commandLine().orElse("").contains(helper.toString()) }.forEach { it.destroyForcibly() }
    }
  }

  @Test
  fun `a scope that ends before any of its coroutines ran still stops the process`() = agentTest { _ ->
    val single = java.util.concurrent.Executors.newSingleThreadExecutor()
    val busy = java.util.concurrent.CountDownLatch(1)
    single.execute { busy.await() }
    val scope = CoroutineScope(single.asCoroutineDispatcher() + SupervisorJob())
    val exit = CompletableDeferred<Int>()
    var started: Process? = null
    try {
      startAgentProcess(scope, listOf("/bin/sleep", "60"), Path.of("/tmp"), emptyMap(), { started = it.process }) { exit.complete(it) }
      scope.cancel()
      busy.countDown()
      withTimeout(5_000) { exit.await() }
    }
    finally {
      busy.countDown()
      started?.destroyForcibly()
      single.shutdown()
    }
  }

  @Test
  fun `stopping lists the family off the dispatcher of whoever stops`() = agentTest { _ ->
    val single = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    val process = ProcessBuilder("/bin/sleep", "60").start()
    try {
      // A listing of the group that takes a while, as on a machine with many processes.
      val family = j3.git.Family(process, grouped = true, began = process.info().startInstant().get(), ps = listOf("/bin/sh", "-c", "/bin/sleep 1.5; exit 1"))
      val stopping = launch(single) { j3.agents.acp.stop(family) }
      delay(200)
      val waited = kotlin.system.measureTimeMillis { withContext(single) {} }
      assertEquals(true, waited < 800, "the dispatcher was held for $waited ms while the family was listed")
      stopping.join()
      withTimeout(5_000) { while (process.isAlive) delay(20) }
    }
    finally {
      process.destroyForcibly()
      single.close()
    }
  }

  @Test
  fun `close all returns after every agent's group has ended`() = agentTest { background ->
    // A sleep time that no other process has: the marker is an argument of the real sleep processes only.
    val marker = "600.${System.nanoTime() % 1_000_000_000}"
    val ending = j3.sessions.EndingAgents()
    val scopes = (1..2).map { CoroutineScope(background.coroutineContext + SupervisorJob()) }
    fun sleeps() = ProcessHandle.allProcesses().filter {
      val info = it.info()
      info.command().orElse("").endsWith("/sleep") && info.arguments().orElse(emptyArray()).contains(marker)
    }.toList()
    var children: List<ProcessHandle> = emptyList()
    try {
      // Each agent starts a sleep child in its own group, the way the Claude adapter runs the claude program.
      for (scope in scopes) {
        startAgentProcess(scope, listOf("/bin/sh", "-c", "/bin/sleep $marker & wait"), Path.of("/tmp"), emptyMap(), { ending.note("/tmp", it.ended) }) {}
      }
      withTimeout(5_000) { while (sleeps().size < 2) delay(20) }
      children = sleeps()
      assertEquals(2, children.size, "one sleep child per agent")
      // What closing every session does: the scopes of the agents end, and the stops begin on threads of their own.
      scopes.forEach { it.cancel() }
      val limit = j3.agents.acp.STOP_LIMIT_MS
      val began = System.nanoTime()
      val all = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.sessions.awaitAllEnds(ending.endsIn { true }, limit) }
      val tookMs = (System.nanoTime() - began) / 1_000_000
      assertEquals(true, all, "every agent ended in time")
      assertEquals(listOf(false, false), children.map { it.isAlive }, "no child of an agent runs after the wait")
      assertEquals(true, tookMs <= limit, "the wait stays within the limit: $tookMs ms")
    }
    finally {
      scopes.forEach { it.cancel() }
      val left = (children + sleeps()).distinctBy { it.pid() }
      left.forEach { it.destroyForcibly() }
      for (child in left) try { child.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
    }
  }

  @Test
  fun `the stop of an agent completes when the agent and what it started are gone`() = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    val note = java.nio.file.Files.createTempDirectory("j3-ended").resolve("child.pid")
    var agent: j3.agents.acp.StartedAgent? = null
    startAgentProcess(scope, listOf("/bin/sh", "-c", "/bin/sleep 60 & echo \$! > '$note'; wait"), Path.of("/tmp"), emptyMap(), { agent = it }) {}
    withTimeout(5_000) { while (!java.nio.file.Files.exists(note) || java.nio.file.Files.readString(note).isBlank()) delay(20) }
    val child = ProcessHandle.of(java.nio.file.Files.readString(note).trim().toLong()).get()
    val started = agent!!
    try {
      delay(200)
      assertEquals(listOf(true, false), listOf(child.isAlive, started.ended.isDone), "the agent and its child run: the stop has not begun")
      scope.cancel()
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { started.ended.get(15, java.util.concurrent.TimeUnit.SECONDS) }
      // Asked at the completion, with no time given after it.
      assertEquals(listOf(false, false), listOf(started.process.isAlive, child.isAlive))
      assertEquals(listOf(true, emptyList<Long>()), listOf(end.allEnded, end.notEnded.map { it.pid() }))
    }
    finally {
      started.process.destroyForcibly()
      child.destroyForcibly()
    }
  }

  @Test
  fun `a stop that leaves a process says which, and that not all ended`() = agentTest { _ ->
    val process = ProcessBuilder("/bin/sleep", "60").start()
    // Not started by the agent. Once the agent is gone, the listing names it as one of the agent's group.
    val other = ProcessBuilder("/bin/sleep", "60").start()
    try {
      val ps = listOf("/bin/sh", "-c", "if kill -0 ${process.pid()} 2>/dev/null; then exit 0; fi; echo ${other.pid()} ${process.pid()}")
      val family = j3.git.Family(process, grouped = true, began = process.info().startInstant().get(), ps = ps)
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, true), listOf(process.isAlive, other.isAlive))
      assertEquals(listOf(false, listOf(other.pid())), listOf(end.allEnded, end.notEnded.map { it.pid() }))
      // Asked again when that process has ended.
      other.destroyForcibly().onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(true, end.allEnded)
    }
    finally {
      process.destroyForcibly()
      other.destroyForcibly()
    }
  }

  @Test
  fun `a stop that could not list the group of the agent does not say that all ended`() = agentTest { _ ->
    val process = ProcessBuilder("/bin/sleep", "60").start()
    try {
      val family = j3.git.Family(process, grouped = true, began = process.info().startInstant().get(), ps = listOf("/bin/sh", "-c", "exit 1"))
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, false, true), listOf(process.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
    }
  }

  /** A process that does not end when it is asked to: it has to be killed. */
  private fun stubborn(): Process {
    val process = ProcessBuilder("/bin/sh", "-c", "trap '' TERM; echo ready; while :; do /bin/sleep 0.05; done").start()
    process.inputStream.read()
    return process
  }

  /** [process] with a kill that throws when [fails], and streams that say whether they were closed. */
  private class Watched(private val process: Process, private val fails: Boolean, private val blocks: Boolean = false) : Process() {
    val closed = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val output = object : java.io.OutputStream() {
      override fun write(b: Int) {}
      override fun close() { closed += "output" }
    }
    private fun input(name: String) = object : java.io.InputStream() {
      override fun read() = -1
      // A close that fails does not skip the streams after it.
      override fun close() { closed += name; throw java.io.IOException("close of $name failed") }
    }
    private val input = input("input")
    private val error = input("error")
    override fun getOutputStream() = output
    override fun getInputStream() = input
    override fun getErrorStream() = error
    override fun waitFor() = process.waitFor()
    override fun exitValue() = process.exitValue()
    override fun isAlive() = process.isAlive
    override fun pid() = process.pid()
    override fun toHandle(): ProcessHandle = if (fails) Unkillable(process.toHandle()) else process.toHandle()
    override fun onExit(): java.util.concurrent.CompletableFuture<Process> = process.onExit().thenApply { this }
    override fun destroy() { if (fails) error("the kill failed") else process.destroy() }
    override fun destroyForcibly(): Process {
      // As when the close of a stream, which the kill of a process includes, waits for a writer.
      if (blocks) java.util.concurrent.CountDownLatch(1).await()
      if (fails) error("the kill failed") else process.destroyForcibly()
      return this
    }
  }

  /** A process whose every kill throws. */
  private class Unkillable(private val handle: ProcessHandle) : ProcessHandle by handle {
    override fun destroy(): Boolean = error("the kill failed")
    override fun destroyForcibly(): Boolean = error("the kill failed")
  }

  @Test
  fun `a stop whose listing of the family throws still ends the agent, and does not say that all ended`() = agentTest { _ ->
    val process = stubborn()
    try {
      // No group that a later listing could show to be empty.
      val family = object : j3.git.Family(process) {
        override fun members(): List<ProcessHandle> = error("the listing failed")
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      // The agent's own process is seen dead. What it started was not listed.
      assertEquals(listOf(false, false, true), listOf(process.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a look that throws while an agent is stopped does not skip the kills`() = agentTest { _ ->
    val process = stubborn()
    val helper = stubborn()
    try {
      val family = object : j3.git.Family(process) {
        override fun look() = error("the look failed")
        override fun lookUnder() = error("the look failed")
        override fun held(): List<ProcessHandle> = listOf(helper.toHandle(), process.toHandle())
        override fun killGroup(): j3.git.GroupEnd = error("the listing failed")
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      // Killed all the same. The looks failed: what else the agent started is not known.
      assertEquals(listOf(false, false, false, true), listOf(process.isAlive, helper.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
      helper.destroyForcibly()
    }
  }

  @Test
  fun `one process whose kill throws does not save the others, and the stop names it`() = agentTest { _ ->
    val process = stubborn()
    val first = stubborn()
    val second = stubborn()
    try {
      val family = object : j3.git.Family(process) {
        override fun members(): List<ProcessHandle> = held()
        override fun held(): List<ProcessHandle> = listOf(Unkillable(first.toHandle()), second.toHandle(), process.toHandle())
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, false, true), listOf(process.isAlive, second.isAlive, first.isAlive))
      assertEquals(listOf(false, listOf(first.pid())), listOf(end.allEnded, end.notEnded.map { it.pid() }))
    }
    finally {
      process.destroyForcibly()
      first.destroyForcibly()
      second.destroyForcibly()
    }
  }

  @Test
  fun `a stop that could not kill the agent's own process says that it has not ended, and closes its streams`() = agentTest { _ ->
    val process = stubborn()
    try {
      val watched = Watched(process, fails = true)
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(j3.git.Family(watched)).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(true, false, listOf(process.pid())), listOf(process.isAlive, end.allEnded, end.notEnded.map { it.pid() }))
      withTimeout(5_000) { while (watched.closed.size < 3) delay(20) }
      assertEquals(setOf("output", "input", "error"), watched.closed.toSet())
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a stop is over in time when the kill of the agent's process as a whole would wait`() = agentTest { _ ->
    val process = stubborn()
    try {
      val watched = Watched(process, fails = false, blocks = true)
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(j3.git.Family(watched)).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, true), listOf(process.isAlive, end.allEnded))
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a stop that could not list the agent's processes or its group does not say that all ended`() = agentTest { _ ->
    val process = stubborn()
    try {
      val family = object : j3.git.Family(process, grouped = true, began = process.info().startInstant().get()) {
        override fun members(): List<ProcessHandle> = error("the listing failed")
        override fun killGroup(): j3.git.GroupEnd = error("the listing failed")
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, false, true), listOf(process.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a stop whose last listing of the group failed stays unsure when the process it knows of has ended`() = agentTest { _ ->
    val process = stubborn()
    val other = ProcessBuilder("/bin/sleep", "60").start()
    try {
      val family = object : j3.git.Family(process, grouped = true, began = process.info().startInstant().get()) {
        override fun members(): List<ProcessHandle> = listOf(process.toHandle())
        // Left alone in one round. The listing of the next round failed.
        override fun killGroup() = j3.git.GroupEnd(false, 1, listOf(other.toHandle()))
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, listOf(other.pid())), listOf(end.allEnded, end.notEnded.map { it.pid() }))
      other.destroyForcibly().onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(listOf(false, true), listOf(end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
      other.destroyForcibly()
    }
  }

  @Test
  fun `a stop whose first listing failed says that all ended when the whole group was listed after it`() = agentTest { _ ->
    val process = stubborn()
    try {
      val family = object : j3.git.Family(process, grouped = true, began = process.info().startInstant().get()) {
        override fun members(): List<ProcessHandle> = error("the listing failed")
        override fun killGroup() = j3.git.GroupEnd(true, 0)
      }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(family).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, true, false), listOf(process.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
    }
  }

  /** [process] as a process that gives no handle of itself. */
  private class NoHandle(private val process: Process) : Process() {
    override fun getOutputStream() = process.outputStream
    override fun getInputStream() = process.inputStream
    override fun getErrorStream() = process.errorStream
    override fun waitFor() = process.waitFor()
    override fun exitValue() = process.exitValue()
    override fun isAlive() = process.isAlive
    override fun pid() = process.pid()
    override fun toHandle(): ProcessHandle = throw UnsupportedOperationException("no handle")
    override fun onExit(): java.util.concurrent.CompletableFuture<Process> = process.onExit().thenApply { this }
    override fun destroy() = process.destroy()
    override fun destroyForcibly(): Process {
      process.destroyForcibly()
      return this
    }
  }

  @Test
  fun `a stop that cannot get the handle of the agent's process still ends it and completes, and does not say that all ended`() = agentTest { _ ->
    val process = stubborn()
    try {
      val ended = java.util.concurrent.CompletableFuture<AgentEnd>()
      runCatching { j3.agents.acp.stop(j3.git.Family(NoHandle(process)), ended) }
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { ended.get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, false, true), listOf(process.isAlive, end.allEnded, end.unsure))
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a start that fails after the process was made ends the process and completes its end`() = agentTest { background ->
    val scope = CoroutineScope(background.coroutineContext + SupervisorJob())
    var agent: j3.agents.acp.StartedAgent? = null
    try {
      val failure = runCatching {
        startAgentProcess(scope, listOf("/bin/sleep", "60"), Path.of("/tmp"), emptyMap(), {
          agent = it
          error("the start was not noted")
        }) {}
      }.exceptionOrNull()
      assertEquals("the start was not noted", failure?.message)
      val started = agent!!
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { started.ended.get(15, java.util.concurrent.TimeUnit.SECONDS) }
      // Nothing stops this process later: no clean-up was put in place for it.
      assertEquals(listOf(false, false), listOf(started.process.isAlive, end.allEnded))
    }
    finally {
      agent?.process?.destroyForcibly()
      scope.cancel()
    }
  }

  /** [process] with a listing of what it started that also names [others], and then fails when [fails]. */
  private class Listing(private val process: Process, private val others: List<ProcessHandle>, private val fails: Boolean = false) : Process() {
    override fun getOutputStream() = process.outputStream
    override fun getInputStream() = process.inputStream
    override fun getErrorStream() = process.errorStream
    override fun waitFor() = process.waitFor()
    override fun exitValue() = process.exitValue()
    override fun isAlive() = process.isAlive
    override fun pid() = process.pid()
    override fun info(): ProcessHandle.Info = process.info()
    override fun toHandle(): ProcessHandle = process.toHandle()
    override fun onExit(): java.util.concurrent.CompletableFuture<Process> = process.onExit().thenApply { this }
    override fun destroy() = process.destroy()
    override fun destroyForcibly(): Process {
      process.destroyForcibly()
      return this
    }
    override fun descendants(): java.util.stream.Stream<ProcessHandle> {
      val named = java.util.stream.Stream.concat(others.stream(), process.descendants())
      return if (fails) java.util.stream.Stream.concat(named, java.util.stream.Stream.generate<ProcessHandle> { error("the listing failed") }.limit(1)) else named
    }
  }

  @Test
  fun `a failed start ends the agent and what it started, and leaves a listed process that is not tied to the agent`() = agentTest { _ ->
    val process = ProcessBuilder("/bin/sh", "-c", "/bin/sleep 60 & echo ready; wait").start()
    process.inputStream.read()
    val child = process.children().findFirst().get()
    // Not started by the agent, and begun after it: as when the number of the agent's process has passed to another program.
    val other = ProcessBuilder("/bin/sleep", "60").start()
    try {
      val ended = java.util.concurrent.CompletableFuture<AgentEnd>()
      withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.endUnstopped(Listing(process, listOf(other.toHandle())), ended) }
      val end = ended.get(1, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(listOf(false, false, true), listOf(process.isAlive, child.isAlive, other.isAlive))
      // The process that was left alone is named: nobody is told that all ended.
      assertEquals(listOf(listOf(other.pid()), true), listOf(end.notEnded.map { it.pid() }, end.unsure))
    }
    finally {
      process.destroyForcibly()
      child.destroyForcibly()
      other.destroyForcibly()
    }
  }

  @Test
  fun `a failed start whose listing fails part way leaves a listed process that is not tied to the agent`() = agentTest { _ ->
    val process = ProcessBuilder("/bin/sh", "-c", "/bin/sleep 60 & echo ready; wait").start()
    process.inputStream.read()
    val child = process.children().findFirst().get()
    val other = ProcessBuilder("/bin/sleep", "60").start()
    try {
      val ended = java.util.concurrent.CompletableFuture<AgentEnd>()
      withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.endUnstopped(Listing(process, listOf(other.toHandle()), fails = true), ended) }
      ended.get(1, java.util.concurrent.TimeUnit.SECONDS)
      // What the listing named before it failed is treated as any other: the agent's is ended, the rest is not.
      assertEquals(listOf(false, false, true), listOf(process.isAlive, child.isAlive, other.isAlive))
    }
    finally {
      process.destroyForcibly()
      child.destroyForcibly()
      other.destroyForcibly()
    }
  }

  @Test
  fun `a stop closes the streams of the agent's process`() = agentTest { _ ->
    val process = stubborn()
    try {
      val watched = Watched(process, fails = false)
      val end = withContext(kotlinx.coroutines.Dispatchers.IO) { j3.agents.acp.stop(j3.git.Family(watched)).get(15, java.util.concurrent.TimeUnit.SECONDS) }
      assertEquals(listOf(false, true), listOf(process.isAlive, end.allEnded))
      withTimeout(5_000) { while (watched.closed.size < 3) delay(20) }
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a missing command fails with a plain message`() = agentTest { background ->
    val error = runCatching { startAgentProcess(background, listOf("/nonexistent/agent"), Path.of("/tmp"), emptyMap()) {} }.exceptionOrNull()
    assertEquals("Could not start the agent: /nonexistent/agent was not found.", error?.message)
  }

  @Test
  fun `a missing working folder fails with a plain message`() = agentTest { background ->
    val error = runCatching { startAgentProcess(background, listOf("/bin/sh"), Path.of("/nonexistent/folder"), emptyMap()) {} }.exceptionOrNull()
    assertEquals("Could not start the agent: the folder /nonexistent/folder does not exist.", error?.message)
  }
}

class ProcessAgentConnectionTest {
  @Test
  fun `the command resolver can report what it is doing`() = agentTest { background ->
    val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, onStatus ->
      onStatus("Downloading…")
      listOf("/bin/sh", "-c", "exit 7")
    }
    runCatching { connection.start(Path.of("/tmp"), null) { seen += it } }
    assertEquals(listOf("Downloading…"), seen.toList())
    connection.close()
  }


  @Test
  fun `the exit of the agent's process is told with its code`() = agentTest { background ->
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ -> listOf("/bin/sh", "-c", "exit 7") }
    val exited = connection.exited!!
    assertEquals(false, exited.isCompleted)
    runCatching { connection.start(java.nio.file.Path.of("/tmp")) }
    assertEquals(7, kotlinx.coroutines.withTimeout(10_000) { exited.await() })
    connection.close()
  }

  @Test
  fun `an agent process that dies before answering fails the start with its exit code`() = agentTest { background ->
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ -> listOf("/bin/sh", "-c", "exit 7") }
    val error = runCatching { connection.start(Path.of("/tmp")) }.exceptionOrNull()
    assertEquals("Agent process exited (code 7)", error?.message)
    connection.close()
  }

  @Test
  fun `a close while the command is resolved, as during a download, ends the start and starts no process`() = agentTest { background ->
    val resolving = CompletableDeferred<Unit>()
    val resolved = CompletableDeferred<Unit>()
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ ->
      resolving.complete(Unit)
      resolved.await()
      listOf("/bin/sh", "-c", "sleep 60")
    }
    val start = async { runCatching { connection.start(Path.of("/tmp")) } }
    withTimeout(10_000) { resolving.await() }
    connection.close()
    resolved.complete(Unit)
    val result = withTimeout(10_000) { start.await() }
    assertEquals("The agent was closed before it started.", result.exceptionOrNull()?.message)
    assertNull(connection.started)
  }

  @Test
  fun `a command that cannot be resolved fails the start with the resolver's message`() = agentTest { background ->
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ -> throw AgentInstallException("Could not download the Claude agent: timeout") }
    val error = runCatching { connection.start(Path.of("/tmp")) }.exceptionOrNull()
    assertEquals("Could not download the Claude agent: timeout", error?.message)
  }

  /**
   * A program that answers `initialize`, `session/options` with a model select of two models, and `session/new`. It
   * writes the method of each line it reads to the file `methods` in [folder], and the line itself to `lines`. With [exitAfterGreeting], it exits after its
   * answer to `initialize` instead.
   */
  private fun optionsAgent(folder: java.nio.file.Path, exitAfterGreeting: Boolean = false): String {
    val file = folder.resolve("options-agent.sh")
    val methods = folder.resolve("methods")
    val lines = folder.resolve("lines")
    val options = """{"configOptions":[{"type":"select","id":"model","name":"Model","category":"model","currentValue":"m1",""" +
                  """"options":[{"value":"m1","name":"Model One"},{"value":"m2","name":"Model Two"}]}]}"""
    java.nio.file.Files.writeString(file, """#!/bin/sh
while read line; do
  id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
  method=$(printf '%s' "${'$'}line" | sed -n 's/.*"method":"\([^"]*\)".*/\1/p')
  echo "${'$'}method" >> '$methods'
  printf '%s\n' "${'$'}line" >> '$lines'
  case "${'$'}method" in
    initialize)
      echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
      ${if (exitAfterGreeting) "exit 4" else ":"} ;;
    session/options)
      echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":$options}' ;;
    session/new)
      echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}' ;;
  esac
done
sleep 60
""")
    file.toFile().setExecutable(true)
    return file.toString()
  }

  @Test
  fun `session options run the agent's process, ask once, and end it`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = optionsAgent(folder)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    val options = try {
      withTimeout(10_000) { connection.sessionOptions(folder, null) }
    }
    finally {
      connection.close()
    }
    assertEquals(
      SessionOptions.Listed(listOf(ModelChoice("m1", "Model One"), ModelChoice("m2", "Model Two")), emptyList(), "m1"),
      options,
    )
    assertEquals(listOf("initialize", "session/options"), java.nio.file.Files.readAllLines(folder.resolve("methods")))
    withContext(kotlinx.coroutines.Dispatchers.IO) { connection.ended!!.get(5, java.util.concurrent.TimeUnit.SECONDS) }
  }

  @Test
  fun `a process that exits before it answers is not learned`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = optionsAgent(folder, exitAfterGreeting = true)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      assertEquals(SessionOptions.NotLearned(OPTIONS_ERROR), withTimeout(10_000) { connection.sessionOptions(folder, null) })
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a close while the command is resolved starts no process`() = agentTest { background ->
    val resolving = CompletableDeferred<Unit>()
    val resolved = CompletableDeferred<Unit>()
    val connection = j3.agents.acp.ProcessAgentConnection(background, emptyMap()) { _, _ ->
      resolving.complete(Unit)
      resolved.await()
      listOf("/bin/sh", "-c", "sleep 60")
    }
    val options = async { runCatching { connection.sessionOptions(Path.of("/tmp"), null) } }
    withTimeout(10_000) { resolving.await() }
    connection.close()
    resolved.complete(Unit)
    val result = withTimeout(10_000) { options.await() }
    assertEquals("The agent was closed before it started.", result.exceptionOrNull()?.message)
    assertNull(connection.started)
  }

  @Test
  fun `the start limit passes session options on`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = optionsAgent(folder)
    val connection = StartLimit(
      j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }, 10_000, "too long",
    )
    val options = try {
      withTimeout(10_000) { connection.sessionOptions(folder, null) }
    }
    finally {
      connection.close()
    }
    assertEquals(
      SessionOptions.Listed(listOf(ModelChoice("m1", "Model One"), ModelChoice("m2", "Model Two")), emptyList(), "m1"),
      options,
    )
  }

  /** The `_meta` of the last request of [method] that [optionsAgent] in [folder] read; null when it had none. */
  private fun sentMeta(folder: java.nio.file.Path, method: String): kotlinx.serialization.json.JsonElement? =
    java.nio.file.Files.readAllLines(folder.resolve("lines"))
      .map { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }
      .last { (it["method"] as? kotlinx.serialization.json.JsonPrimitive)?.content == method }
      .let { (it["params"] as kotlinx.serialization.json.JsonObject)["_meta"] }

  private val hooksOff = kotlinx.serialization.json.Json.parseToJsonElement(
    """{"claudeCode":{"options":{"settings":{"disableAllHooks":true}}}}""",
  ) as kotlinx.serialization.json.JsonObject

  @Test
  fun `session options through the start limit send the check's meta`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = optionsAgent(folder)
    val connection = StartLimit(
      j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }, 10_000, "too long",
    )
    try {
      assertEquals(true, withTimeout(10_000) { connection.sessionOptions(folder, hooksOff) } is SessionOptions.Listed)
    }
    finally {
      connection.close()
    }
    assertEquals(hooksOff, sentMeta(folder, "session/options"))
  }

  @Test
  fun `a start for a check through the start limit sends the check's meta with the new session`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = optionsAgent(folder)
    val connection = StartLimit(
      j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }, 10_000, "too long",
    )
    try {
      assertEquals("s1", withTimeout(10_000) { connection.startForCheck(folder, hooksOff) }.sessionId)
    }
    finally {
      connection.close()
    }
    assertEquals(listOf("initialize", "session/new"), java.nio.file.Files.readAllLines(folder.resolve("methods")))
    assertEquals(hooksOff, sentMeta(folder, "session/new"))
  }

  /** A program that answers the first two requests of the agent protocol and then says it changed its mode. */
  private fun modeAgent(folder: java.nio.file.Path): String {
    val file = folder.resolve("mode-agent.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    java.nio.file.Files.writeString(file, """#!/bin/sh
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1","modes":{"currentModeId":"default","availableModes":[{"id":"default","name":"Ask first"},{"id":"full","name":"Full Auto"}]}}}'
sleep 0.5
echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":{"sessionUpdate":"current_mode_update","currentModeId":"full"}}}'
sleep 60
""")
    file.toFile().setExecutable(true)
    return file.toString()
  }

  @Test
  fun `the modes of a program and what it says about its mode between turns come through`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = modeAgent(folder)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      val info = connection.start(folder)
      assertEquals(listOf("default", "full"), info.modeIds)
      assertEquals("default", info.currentModeId)
      assertEquals(mapOf("default" to "Ask first", "full" to "Full Auto"), info.modeNames)
      assertEquals(
        AgentEvent.ModeChanged("full"),
        kotlinx.coroutines.withTimeoutOrNull(10_000) { connection.modeAnnouncements.first() },
      )
    }
    finally {
      connection.close()
    }
  }

  /** A program that answers the first two requests of the agent protocol, then says one word with no prompt, then does [then]. */
  private fun wakingAgent(folder: java.nio.file.Path, then: String): String {
    val file = folder.resolve("waking-agent.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    java.nio.file.Files.writeString(file, """#!/bin/sh
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
sleep 0.5
echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"ended"}}}}'
$then
""")
    file.toFile().setExecutable(true)
    return file.toString()
  }

  @Test
  fun `work that a program does with no prompt comes through as an own turn`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = wakingAgent(folder, "sleep 60")
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      assertNull(connection.takeOwnTurn())
      connection.start(folder)
      withTimeout(10_000) { connection.ownTurnSignals.first() }
      val turn = connection.takeOwnTurn() ?: error("no own turn")
      assertEquals(AgentEvent.MessageChunk("ended"), withTimeout(10_000) { turn.events.first() })
      assertNull(turn.endedBy)
      assertNull(connection.takeOwnTurn())
    }
    finally {
      connection.close()
    }
  }

  /**
   * A program that answers the first two requests of the agent protocol and one prompt. In the prompt a call starts a
   * background subagent. After the result of the prompt the program sends a step of that subagent, then [then].
   */
  private fun launchingAgent(folder: java.nio.file.Path, then: String): String {
    val file = folder.resolve("launching-agent.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    fun update(body: String) = """echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":$body}}'"""
    java.nio.file.Files.writeString(file, """#!/bin/sh
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
read line; $id
${update("""{"sessionUpdate":"tool_call","toolCallId":"agent-1","title":"Task","kind":"think","status":"pending","_meta":{"claudeCode":{"toolName":"Agent"}}}""")}
${update("""{"sessionUpdate":"tool_call_update","toolCallId":"agent-1","_meta":{"claudeCode":{"toolResponse":{"isAsync":true,"agentId":"a2c56e17aeb4150b0"},"toolName":"Agent"}}}""")}
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"stopReason":"end_turn"}}'
sleep 0.5
${update("""{"sessionUpdate":"tool_call","toolCallId":"step-1","title":"sleep 12","kind":"execute","status":"pending","_meta":{"claudeCode":{"toolName":"Bash","parentToolUseId":"agent-1"}}}""")}
$then
""")
    file.toFile().setExecutable(true)
    return file.toString()
  }

  @Test
  fun `a step of a background subagent that a program sends after the result of its prompt comes through as a step`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = launchingAgent(folder, "sleep 60")
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      connection.start(folder)
      val events = withTimeout(10_000) { connection.prompt("go").toList() }
      assertEquals(
        j3.threads.BackgroundStart("a2c56e17aeb4150b0", "", j3.threads.BackgroundKind.SUBAGENT),
        events.filterIsInstance<AgentEvent.ToolCallUpdated>().single().background,
      )
      assertEquals(AgentEvent.TurnEnded("end_turn"), events.last())
      val step = withTimeout(10_000) { connection.backgroundSteps.first() } as AgentEvent.ToolCallStarted
      assertEquals("step-1" to "agent-1", step.id to step.parent)
      assertNull(connection.takeOwnTurn())
      // The session tells the end of the subagent through the wrapper, and gets the place of the last step on the wire.
      var last = 0L
      connection.backgroundAgentEnded("agent-1") { last = it }
      assertEquals(step.wire, last)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a process that ends in an own turn ends the turn with a failure`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    val program = wakingAgent(folder, "sleep 2\nexit 3")
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      connection.start(folder)
      withTimeout(10_000) { connection.ownTurnSignals.first() }
      val turn = connection.takeOwnTurn() ?: error("no own turn")
      val events = withTimeout(15_000) { turn.events.toList() }
      assertEquals(listOf(AgentEvent.MessageChunk("ended"), AgentEvent.Failed("Agent process exited (code 3)")), events)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `the events that an own turn has when the process ends are given before the failure`(@org.junit.jupiter.api.io.TempDir folder: java.nio.file.Path) = agentTest { background ->
    // 200 words more, then the exit 3 s later: the connection has each word by then. The reader starts after the exit, and is slower than the events.
    val chunk = """echo '{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"c'${'$'}i'"}}}}'"""
    val program = wakingAgent(folder, "i=0\nwhile [ ${'$'}i -lt 200 ]; do\n$chunk\ni=${'$'}((i+1))\ndone\nsleep 3\nexit 3")
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program) }
    try {
      connection.start(folder)
      withTimeout(10_000) { connection.ownTurnSignals.first() }
      val turn = connection.takeOwnTurn() ?: error("no own turn")
      assertEquals(3, withTimeout(15_000) { connection.exited.await() })
      val events = ArrayList<AgentEvent>()
      withTimeout(15_000) {
        turn.events.collect {
          events += it
          delay(1)
        }
      }
      assertEquals(listOf(AgentEvent.MessageChunk("ended")) + (0 until 200).map { AgentEvent.MessageChunk("c$it") } + AgentEvent.Failed("Agent process exited (code 3)"), events)
    }
    finally {
      connection.close()
    }
  }

  @Test
  fun `a line of the agent longer than the limit ends the connection with a failure`() = agentTest { background ->
    val folder = java.nio.file.Files.createTempDirectory("j3-long-line")
    val program = folder.resolve("long-line.sh")
    java.nio.file.Files.writeString(program, "#!/bin/sh\nhead -c 5000 /dev/zero | tr '\\0' 'x'\necho\nsleep 60\n")
    program.toFile().setExecutable(true)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin"), lineMaxBytes = 1_000) { _, _ -> listOf(program.toString()) }
    try {
      val failure = assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { withTimeout(15_000) { connection.start(folder) } } }
      assertEquals("The agent sent a line longer than 64 MB. j3 stopped the connection.", failure.message)
    }
    finally {
      connection.close()
      folder.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a process that ends in a turn ends the turn with a failure`() = agentTest { background ->
    val folder = java.nio.file.Files.createTempDirectory("j3-exit-prompt")
    val program = folder.resolve("exit-prompt.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    java.nio.file.Files.writeString(program, """#!/bin/sh
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
read line
# The conversation closes first, and the exit follows a moment later.
exec 1>&-
sleep 0.3
exit 3
""")
    program.toFile().setExecutable(true)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin")) { _, _ -> listOf(program.toString()) }
    try {
      connection.start(folder)
      val events = withTimeout(15_000) { connection.prompt("hi").toList() }
      assertEquals(AgentEvent.Failed("Agent process exited (code 3)"), events.last())
    }
    finally {
      connection.close()
      folder.toFile().deleteRecursively()
    }
  }

  @Test
  fun `a line of the agent longer than the limit during a prompt ends the turn with a failure and the process`() = agentTest { background ->
    val folder = java.nio.file.Files.createTempDirectory("j3-long-line")
    val program = folder.resolve("long-prompt.sh")
    val id = """id=$(printf '%s' "${'$'}line" | sed -n 's/.*"id":\([0-9]*\).*/\1/p')"""
    java.nio.file.Files.writeString(program, """#!/bin/sh
echo ${'$'}${'$'} > '${folder.resolve("pid")}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"protocolVersion":1,"agentCapabilities":{}}}'
read line; $id
echo '{"jsonrpc":"2.0","id":'${'$'}id',"result":{"sessionId":"s1"}}'
read line
head -c 5000 /dev/zero | tr '\0' 'x'
echo
sleep 60
""")
    program.toFile().setExecutable(true)
    val connection = j3.agents.acp.ProcessAgentConnection(background, mapOf("PATH" to "/usr/bin:/bin"), lineMaxBytes = 1_000) { _, _ -> listOf(program.toString()) }
    try {
      connection.start(folder)
      val events = withTimeout(15_000) { connection.prompt("hi").toList() }
      assertEquals(AgentEvent.Failed("The agent sent a line longer than 64 MB. j3 stopped the connection."), events.last())
      val pid = java.nio.file.Files.readString(folder.resolve("pid")).trim().toLong()
      withTimeout(8_000) { while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) delay(50) }
      assertEquals(false, ProcessHandle.of(pid).map { it.isAlive }.orElse(false))
    }
    finally {
      connection.close()
      folder.toFile().deleteRecursively()
    }
  }
}
