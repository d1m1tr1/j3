package j3.git

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class GitCliTest {
  @Test
  fun `a command that does not finish is stopped at the time limit`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    val started = System.currentTimeMillis()
    // Stands in for a git that hangs: it prints something and then never exits.
    val run = runProcess(dir, listOf("/bin/sh", "-c", "echo partial; sleep 30"), timeoutSeconds = 1)
    assertTrue(System.currentTimeMillis() - started < 6_000)
    assertFalse(run.ok)
    assertTrue(run.errors.contains("did not finish"), run.errors)
  }

  @Test
  fun `a command whose caller is interrupted is stopped, and its process does not stay behind`() {
    val dir = Files.createTempDirectory("j3-git")
    val marker = dir.resolve("pid")
    var failure: Throwable? = null
    val caller = Thread {
      try { runProcess(dir.toString(), listOf("/bin/sh", "-c", "echo $$ > pid; exec sleep 30"), timeoutSeconds = 60) } catch (e: Throwable) { failure = e }
    }
    caller.start()
    val waitUntil = System.currentTimeMillis() + 10_000
    while ((!Files.exists(marker) || Files.readString(marker).isBlank()) && System.currentTimeMillis() < waitUntil) Thread.sleep(20)
    val pid = Files.readString(marker).trim().toLong()
    caller.interrupt()
    caller.join(5_000)
    assertFalse(caller.isAlive)
    assertTrue(failure is InterruptedException, failure.toString())
    val process = ProcessHandle.of(pid)
    val gone = System.currentTimeMillis() + 5_000
    while (process.isPresent && process.get().isAlive && System.currentTimeMillis() < gone) Thread.sleep(20)
    assertFalse(process.isPresent && process.get().isAlive)
  }

  @Test
  fun `a command stopped at its time limit, or by an interruption, is gone with its children when the call is over`() {
    val dir = Files.createTempDirectory("j3-git")
    // A parent with a child of its own: both must be gone the moment the caller goes on, not a while later.
    val script = "sleep 30 & echo $! > child; echo $$ > parent; wait"
    runProcess(dir.toString(), listOf("/bin/sh", "-c", script), timeoutSeconds = 1)
    for (name in listOf("parent", "child")) {
      val pid = Files.readString(dir.resolve(name)).trim().toLong()
      assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "$name is still running after the time limit")
    }
    Files.delete(dir.resolve("parent")); Files.delete(dir.resolve("child"))
    val caller = Thread { try { runProcess(dir.toString(), listOf("/bin/sh", "-c", script), timeoutSeconds = 60) } catch (_: InterruptedException) {} }
    caller.start()
    val waitUntil = System.currentTimeMillis() + 10_000
    while ((!Files.exists(dir.resolve("parent")) || Files.readString(dir.resolve("parent")).isBlank()) && System.currentTimeMillis() < waitUntil) Thread.sleep(20)
    val pids = listOf("parent", "child").map { Files.readString(dir.resolve(it)).trim().toLong() }
    caller.interrupt()
    caller.join(10_000)
    assertFalse(caller.isAlive)
    for (pid in pids) assertFalse(ProcessHandle.of(pid).map { it.isAlive }.orElse(false), "$pid is still running after the interruption")
  }

  @Test
  fun `output and errors are kept apart`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    val run = runProcess(dir, listOf("/bin/sh", "-c", "echo answer; echo warning 1>&2"), timeoutSeconds = 10)
    assertTrue(run.ok)
    assertEquals("answer", run.output)
    assertEquals("warning", run.errors)
  }

  @Test
  fun `a list is read field by field and no further than the limit`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    assertEquals(listOf("a", "b c", "d"), runFields(dir, listOf("/bin/sh", "-c", "printf 'a\\0b c\\0d\\0'"), limit = 10, timeoutSeconds = 10))
    // Stands in for a checkout with no end of files: only the limit is read, and the command is not waited for.
    val started = System.currentTimeMillis()
    val capped = runFields(dir, listOf("/bin/sh", "-c", "yes path | tr '\\n' '\\0'"), limit = 5, timeoutSeconds = 20)
    assertEquals(List(5) { "path" }, capped)
    assertTrue(System.currentTimeMillis() - started < 6_000)
  }

  @Test
  fun `a list from a command that failed or hung is no list`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    assertEquals(null, runFields(dir, listOf("/bin/sh", "-c", "printf 'a\\0'; exit 3"), limit = 10, timeoutSeconds = 10))
    val started = System.currentTimeMillis()
    assertEquals(null, runFields(dir, listOf("/bin/sh", "-c", "printf 'a\\0'; sleep 30"), limit = 10, timeoutSeconds = 1))
    assertTrue(System.currentTimeMillis() - started < 6_000)
  }

  @Test
  fun `a command that prints more than the cap is stopped and counts as failed`() {
    val dir = Files.createTempDirectory("j3-git")
    val started = System.currentTimeMillis()
    // Stands in for a git that lists a folder with no end of files.
    val run = runProcess(dir.toString(), listOf("/bin/sh", "-c", "echo $$ > pid; exec yes line"), timeoutSeconds = 30, maxOutputBytes = 100_000)
    assertTrue(System.currentTimeMillis() - started < 10_000)
    assertFalse(run.ok)
    assertEquals(0, run.stdout.size)
    assertTrue(run.errors.contains("printed more than"), run.errors)
    val process = ProcessHandle.of(Files.readString(dir.resolve("pid")).trim().toLong())
    assertFalse(process.isPresent && process.get().isAlive)
    // Output up to the cap is an answer like any other.
    assertEquals("ok", runProcess(dir.toString(), listOf("/bin/sh", "-c", "echo ok"), timeoutSeconds = 10, maxOutputBytes = 3).output)
  }

  @Test
  fun `git work for one folder runs one at a time, and other folders do not wait for it`() {
    val inside = java.util.concurrent.atomic.AtomicInteger()
    val most = java.util.concurrent.atomic.AtomicInteger()
    val workers = List(6) {
      Thread {
        repeat(20) {
          oneGitAtATime("/one/folder") {
            most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            Thread.sleep(1)
            inside.decrementAndGet()
          }
        }
      }
    }
    workers.forEach { it.start() }
    workers.forEach { it.join(20_000) }
    assertEquals(1, most.get())
    // The same caller may ask again inside its turn, and another folder is not held up.
    val other = java.util.concurrent.CompletableFuture<String>()
    val answer = oneGitAtATime("/one/folder") {
      oneGitAtATime("/one/folder") {
        Thread { other.complete(oneGitAtATime("/another/folder") { "free" }) }.start()
        other.get(5, java.util.concurrent.TimeUnit.SECONDS)
      }
    }
    assertEquals("free", answer)
  }

  @Test
  fun `what a command prints as errors is kept up to a cap, and the command still ends`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    val run = runProcess(dir, listOf("/bin/sh", "-c", "yes problem | head -c 3000000 1>&2; echo done"), timeoutSeconds = 30)
    assertTrue(run.ok)
    assertEquals("done", run.output)
    assertTrue(run.errors.startsWith("problem"), run.errors.take(40))
    assertTrue(run.errors.length <= 70_000, run.errors.length.toString())
  }

  @Test
  fun `every git command waits for the folder's turn, however the folder is written`() {
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val link = Files.createSymbolicLink(dir.resolveSibling(dir.fileName.toString() + "-link"), dir)
    val holding = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    val holder = Thread { oneGitAtATime(link.toString()) { holding.countDown(); release.await() } }
    holder.start()
    holding.await()
    val done = java.util.concurrent.atomic.AtomicBoolean()
    val runner = Thread { runGit(dir.toString() + "/.", "--version"); done.set(true) }
    runner.start()
    runner.join(700)
    val early = done.get()
    if (early) release.countDown()
    assertFalse(early)
    // A caller told to stop while it waits does not run at all.
    var ran = false
    var failure: Throwable? = null
    val waiter = Thread { try { oneGitAtATime(dir.toString()) { ran = true } } catch (e: Throwable) { failure = e } }
    waiter.start()
    Thread.sleep(100)
    waiter.interrupt()
    waiter.join(5_000)
    assertTrue(failure is InterruptedException, failure.toString())
    assertFalse(ran)
    release.countDown()
    runner.join(10_000)
    assertTrue(done.get())
    Files.delete(link)
  }

  @Test
  fun `a command whose output cannot be read to its end counts as failed, not as an empty answer`() {
    val dir = Files.createTempDirectory("j3-git")
    val started = System.currentTimeMillis()
    // The command ends, and something it started keeps its output open: the end of the output never comes.
    // The command runs for a while after it started the other: j3 sees what it started.
    val run = runProcess(dir.toString(), listOf("/bin/sh", "-c", "sleep 30 & echo $! > child; echo partial; sleep 2"), timeoutSeconds = 30, readerWaitMs = 300)
    assertTrue(System.currentTimeMillis() - started < 6_000)
    assertFalse(run.ok)
    assertEquals(0, run.stdout.size)
    assertTrue(run.errors.contains("could not be read to its end"), run.errors)
    // What held the output open is gone too, although the command that started it had ended already.
    val child = Files.readString(dir.resolve("child")).trim().toLong()
    assertFalse(ProcessHandle.of(child).map { it.isAlive }.orElse(false), "the child is still running")
  }

  @Test
  fun `a command that cannot be started is told apart from one that failed`() {
    val dir = Files.createTempDirectory("j3-git").toString()
    org.junit.jupiter.api.Assertions.assertThrows(GitUnavailable::class.java) { runProcess(dir, listOf("j3-no-such-program", "x"), timeoutSeconds = 10) }
    val failed = runProcess(dir, listOf("/bin/sh", "-c", "echo no >&2; exit 127"), timeoutSeconds = 10)
    assertFalse(failed.ok)
    assertEquals("no", failed.errors)
  }

  @Test
  fun `a process that j3 did not see the command start is not stopped`() {
    val dir = Files.createTempDirectory("j3-git")
    // The command is over before j3 looks at what it started. What holds its pipes is then a process like any other:
    // its number, and the number of its group, say nothing about who started it. No read waits for it: the run ends.
    val run = runProcess(
      dir.toString(), listOf("/bin/sh", "-c", "sleep 30 & echo $! > child; echo done"), timeoutSeconds = 30, readerWaitMs = 300, firstLookMs = 60_000,
    )
    val child = ProcessHandle.of(Files.readString(dir.resolve("child")).trim().toLong())
    try {
      assertTrue(run.ok, run.errors)
      assertEquals("done", run.output)
      assertTrue(child.map { it.isAlive }.orElse(false), "a process nobody saw the command start was stopped")
    }
    finally {
      child.ifPresent { it.destroyForcibly() }
    }
  }

  @Test
  fun `a command whose output goes to a file leaves no reader thread when something holds its pipes`() {
    val dir = Files.createTempDirectory("j3-git")
    val out = dir.resolve("out")
    val marker = "j3-d9-${System.nanoTime()}"
    // The output goes to a file: the output pipe is none, and only the error pipe is held, by a process of its own session.
    val script = "(perl -MPOSIX -e 'POSIX::setsid(); sleep 40' $marker &); echo started; sleep 30"
    try {
      val run = runProcess(dir.toString(), listOf("/bin/sh", "-c", script), timeoutSeconds = 1, firstLookMs = 60_000, stdoutTo = out)
      assertFalse(run.ok)
      val until = System.currentTimeMillis() + 3_000
      fun readers() = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name in setOf("j3-git-errors", "j3-git-output") }
      while (readers().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
      assertEquals(emptyList<String>(), readers().map { it.name })
      assertEquals("started", Files.readString(out).trim())
    }
    finally {
      ProcessHandle.allProcesses().filter { handle -> handle.info().arguments().map { marker in it }.orElse(false) }.forEach { it.destroyForcibly() }
    }
  }

  @Test
  fun `a command that outlives its time leaves no reader thread`() {
    val dir = Files.createTempDirectory("j3-git")
    val marker = "j3-d9-${System.nanoTime()}"
    // The child leads a session of its own and holds the output and the errors: its parent ends at once, so nothing stops it with the command.
    val script = "(perl -MPOSIX -e 'POSIX::setsid(); sleep 40' $marker &); echo started; sleep 30"
    try {
      val run = runProcess(dir.toString(), listOf("/bin/sh", "-c", script), timeoutSeconds = 1, firstLookMs = 60_000)
      assertFalse(run.ok)
      assertTrue(run.errors.contains("did not finish"), run.errors)
      val until = System.currentTimeMillis() + 3_000
      fun readers() = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name in setOf("j3-git-errors", "j3-git-output") }
      while (readers().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
      assertEquals(emptyList<String>(), readers().map { it.name })
    }
    finally {
      ProcessHandle.allProcesses().filter { handle -> handle.info().arguments().map { marker in it }.orElse(false) }.forEach { it.destroyForcibly() }
    }
  }

  private data class Case(val template: String, val limit: Long, val interruptAfter: Long, val mustInterrupt: Boolean)

  @Test
  fun `a caller interrupted at any wait for the readers leaves no reader thread`() {
    val dir = Files.createTempDirectory("j3-git")
    val cases = listOf(
      // The command runs when the interruption comes, and a process of its own session holds its pipes: the caller must be told.
      Case("(perl -MPOSIX -e 'POSIX::setsid(); sleep 40' MARKER &); echo started; sleep 30", 30L, 700L, mustInterrupt = true),
      // The command ends at once, and the run may be over before the interruption comes. No read waits for the holder.
      Case("(perl -MPOSIX -e 'POSIX::setsid(); sleep 40' MARKER &); echo started", 30L, 700L, mustInterrupt = false),
      Case("(perl -MPOSIX -e 'POSIX::setsid(); sleep 40' MARKER >/dev/null &)", 30L, 700L, mustInterrupt = false),
    )
    for ((template, limit, interruptAfter, mustInterrupt) in cases) {
      val marker = "j3-d9-${System.nanoTime()}"
      var failure: Throwable? = null
      val caller = Thread {
        try {
          runProcess(dir.toString(), listOf("/bin/sh", "-c", template.replace("MARKER", marker)), timeoutSeconds = limit, readerWaitMs = 20_000, firstLookMs = 60_000)
        }
        catch (e: Throwable) {
          failure = e
        }
      }
      try {
        caller.start()
        Thread.sleep(interruptAfter)
        caller.interrupt()
        caller.join(10_000)
        assertFalse(caller.isAlive, template)
        // Only a command that ends by itself may finish before the interruption.
        if (mustInterrupt) assertTrue(failure is InterruptedException, "$template: $failure")
        else assertTrue(failure == null || failure is InterruptedException, "$template: $failure")
        val until = System.currentTimeMillis() + 3_000
        fun readers() = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name in setOf("j3-git-errors", "j3-git-output") }
        while (readers().isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertEquals(emptyList<String>(), readers().map { it.name }, template)
      }
      finally {
        caller.interrupt()
        ProcessHandle.allProcesses().filter { handle -> handle.info().arguments().map { marker in it }.orElse(false) }.forEach { it.destroyForcibly() }
      }
    }
  }

  @Test
  fun `a listing of the processes that hangs does not hold up the stopping of a command`() {
    val dir = Files.createTempDirectory("j3-git")
    val process = ProcessBuilder("/bin/sh", "-c", "exec sleep 30").directory(dir.toFile()).start()
    val marker = dir.resolve("lister")
    val family = Family(process, grouped = true, began = process.info().startInstant().orElse(java.time.Instant.now()),
                        ps = listOf("/bin/sh", "-c", "echo $$ > '$marker'; exec sleep 30"))
    val started = System.currentTimeMillis()
    killAndWait(family)
    assertTrue(System.currentTimeMillis() - started < 10_000, "stopping waited for the listing")
    assertFalse(process.isAlive)
    // The lister is not left behind either.
    val lister = Files.readString(marker).trim().toLong()
    assertFalse(ProcessHandle.of(lister).map { it.isAlive }.orElse(false), "the lister is still running")
  }

  /** A command that starts one child and waits, the child's handle, and a listing that names [listed] and the child as the command's group. */
  private class Grouped(dir: java.nio.file.Path, clock: (java.time.Instant) -> java.time.Instant = { java.time.Instant.now() }, listed: (Process) -> List<Long> = { emptyList() }) {
    val process: Process = ProcessBuilder("/bin/sh", "-c", "/bin/sleep 30 & echo $! > child; wait").directory(dir.toFile()).start()
    val child: ProcessHandle
    val family: Family

    init {
      val note = dir.resolve("child")
      val until = System.currentTimeMillis() + 5_000
      while ((!Files.exists(note) || Files.readString(note).isBlank()) && System.currentTimeMillis() < until) Thread.sleep(20)
      child = ProcessHandle.of(Files.readString(note).trim().toLong()).get()
      val began = process.info().startInstant().get()
      val lines = (listed(process) + child.pid()).joinToString("; ") { "echo $it ${process.pid()}" }
      // The listing names them once: what was killed is not listed again.
      val ps = listOf("/bin/sh", "-c", "if [ -e '$dir/listed' ]; then exit 0; fi; : > '$dir/listed'; $lines")
      family = Family(process, grouped = true, began = began, ps = ps, now = { clock(began) })
    }

    fun end() {
      child.destroyForcibly()
      process.destroyForcibly()
    }
  }

  @Test
  fun `the end of a group kills a process the command started`() {
    val grouped = Grouped(Files.createTempDirectory("j3-git"))
    try {
      val end = grouped.family.killGroup()
      grouped.child.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
      assertEquals(listOf(true, 0), listOf(end.empty, end.untied))
    }
    finally {
      grouped.end()
    }
  }

  @Test
  fun `a child started while the group is listed is in members`() {
    val dir = Files.createTempDirectory("j3-git")
    val wake = dir.resolve("wake")
    val ready = dir.resolve("ready")
    val childFile = dir.resolve("child.pid")
    val count = dir.resolve("count")
    val agent = dir.resolve("agent.sh")
    assertEquals(0, ProcessBuilder("mkfifo", wake.toString()).start().waitFor())
    Files.writeString(agent, """#!/bin/sh
( exec 3<>'$wake'
  : > '$ready'
  if IFS= read -r _ <&3; then
    /bin/sleep 60 &
    echo ${'$'}! > '${childFile}.tmp'
    /bin/mv '${childFile}.tmp' '$childFile'
  fi
  exec /bin/sleep 60 ) &
wait
""")
    agent.toFile().setExecutable(true)
    val (launch, grouped) = inOwnGroup(listOf(agent.toString()))
    org.junit.jupiter.api.Assumptions.assumeTrue(grouped)
    val process = ProcessBuilder(launch).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val ps = dir.resolve("ps.sh")
    Files.writeString(ps, """#!/bin/sh
if [ ! -e '$count' ]; then
  echo 1 > '$count'
  exec /bin/ps -A -o pid=,pgid=
elif [ "$(/bin/cat '$count')" = "1" ]; then
  echo 2 > '$count'
  echo go > '$wake'
  while [ ! -e '$childFile' ]; do /bin/sleep 0.01; done
  exec /bin/ps -A -o pid=,pgid=
else
  exec /bin/ps -A -o pid=,pgid=
fi
""")
    ps.toFile().setExecutable(true)
    var child: ProcessHandle? = null
    try {
      val until = System.currentTimeMillis() + 5_000
      while (!Files.exists(ready) && System.currentTimeMillis() < until) Thread.sleep(10)
      val family = Family(process, grouped = true, began = process.info().startInstant().get(), ps = listOf(ps.toString()))
      val members = family.members()
      child = ProcessHandle.of(Files.readString(childFile).trim().toLong()).get()
      assertTrue(child in members, "child started during inGroup was missed by members")
    }
    finally {
      process.descendants().forEach { it.destroyForcibly() }
      process.destroyForcibly()
      child?.destroyForcibly()
      dir.toFile().deleteRecursively()
    }
  }

  @Test
  fun `the end of a group leaves a process that began after the listing that names it`() {
    // The listing was made before the child began: the number it names was another process's then.
    val grouped = Grouped(Files.createTempDirectory("j3-git"), clock = { it.minusMillis(1) })
    try {
      grouped.family.look()
      val end = grouped.family.killGroup()
      assertTrue(grouped.child.isAlive, "a process that began after the listing was killed")
      assertEquals(listOf(false, 1), listOf(end.empty, end.untied))
    }
    finally {
      grouped.end()
    }
  }

  @Test
  fun `the end of a group leaves a listed process that the command did not start`() {
    val dir = Files.createTempDirectory("j3-git")
    var other: Process? = null
    // Started after the command, and named by the listing as one of its group: a number that passed to another program.
    val grouped = Grouped(dir, listed = { ProcessBuilder("/bin/sleep", "30").start().also { made -> other = made }.let { listOf(it.pid()) } })
    try {
      val end = grouped.family.killGroup()
      grouped.child.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
      assertTrue(other!!.isAlive, "a process that the command did not start was killed")
      assertEquals(1, end.untied)
    }
    finally {
      other?.destroyForcibly()
      grouped.end()
    }
  }

  @Test
  fun `without perl or ps a command is started as it is`() {
    val dir = Files.createTempDirectory("j3-git")
    val there = Files.createFile(dir.resolve("there"))
    there.toFile().setExecutable(true)
    assertEquals(null, groupLauncher(dir.resolve("no-perl"), there))
    assertEquals(null, groupLauncher(there, dir.resolve("no-ps")))
    assertTrue(groupLauncher(there, there) != null)
  }

  @Test
  fun `a command that only shows something can start no process`() {
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing(), "this system cannot keep a command from starting a process")
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val marker = dir.resolve("ran")
    // An alias that is a command of the shell: git starts it for any other caller.
    val alias = arrayOf("-c", "alias.j3-probe=!touch '$marker'", "j3-probe")
    assertTrue(runGit(dir.toString(), *alias).ok)
    assertTrue(Files.deleteIfExists(marker), "the probe itself does not work")
    val shown = showGit(dir.toString(), *alias)
    assertFalse(shown.ok)
    assertFalse(Files.exists(marker), "the command started a process")
    // The command itself runs as ever.
    assertTrue(showGit(dir.toString(), "--version").output.startsWith("git version"))
    assertEquals(null, gitFields(dir.toString(), 5, *alias))
    assertFalse(Files.exists(marker), "the list command started a process")
  }

  @Test
  fun `a launcher that sets no limit is not used`() {
    val dir = Files.createTempDirectory("j3-git")
    val sh = java.nio.file.Path.of("/bin/sh")
    val perl = java.nio.file.Path.of("/usr/bin/perl")
    assertEquals(null, aloneLauncher(dir.resolve("no-sh"), perl))
    assertEquals(null, aloneLauncher(sh, dir.resolve("no-perl")))
    // A shell that sets no limit.
    val there = Files.writeString(dir.resolve("there"), "#!/bin/sh\nshift 3\nexec \"\$@\"\n")
    there.toFile().setExecutable(true)
    assertEquals(null, aloneLauncher(there, perl))
    // One that never ends does not hold the caller for good.
    val stuck = Files.writeString(dir.resolve("stuck"), "#!/bin/sh\nexec sleep 600\n")
    stuck.toFile().setExecutable(true)
    assertEquals(null, org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(60), org.junit.jupiter.api.function.ThrowingSupplier { aloneLauncher(stuck, perl) }))
  }

  @Test
  fun `where the limit should hold and cannot be set, a command that only shows something is not run`() {
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing(), "this system cannot keep a command from starting a process")
    val dir = Files.createTempDirectory("j3-git").toRealPath().toString()
    noAloneLauncher = true
    try {
      val shown = showGit(dir, "--version")
      assertFalse(shown.ok)
      assertEquals(NOT_ALONE, shown.errors)
      assertEquals(0, shown.stdout.size)
      assertEquals(null, gitFields(dir, 5, "--version"))
      // What the user asks git to do is not held to the limit.
      assertTrue(runGit(dir, "--version").ok)
    }
    finally {
      noAloneLauncher = false
    }
    assertTrue(showGit(dir, "--version").ok)
  }

  @Test
  fun `the git for a command that only shows something is a whole path outside the folder it looks at`() {
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val work = Files.createDirectories(dir.resolve("work"))
    fun program(folder: java.nio.file.Path): java.nio.file.Path {
      val git = Files.writeString(Files.createDirectories(folder).resolve("git"), "#!/bin/sh\n")
      git.toFile().setExecutable(true)
      return git
    }
    val own = program(dir.resolve("bin"))
    val inside = program(work.resolve("tools"))
    program(work)
    val empty = Files.createDirectories(dir.resolve("empty"))
    fun found(path: String?, folder: java.nio.file.Path = work) = displayGit(folder.toString(), path).let { it.path to it.refused }
    // The first git of the search path, as it is named there.
    assertEquals(own.toString() to false, found("$empty:${own.parent}:/usr/bin"))
    // An entry that is not a whole path names a folder by where the command runs: it is passed over.
    assertEquals(own.toString() to false, found(".:tools::${own.parent}"))
    // A git in the folder is passed over, under any name of the folder, and so is a link to it.
    val alias = Files.createSymbolicLink(dir.resolve("alias"), work)
    val linked = Files.createDirectories(dir.resolve("linked"))
    Files.createSymbolicLink(linked.resolve("git"), inside)
    assertEquals(own.toString() to false, found("$work:${inside.parent}:$alias:$alias/tools:$linked:${own.parent}"))
    assertEquals(null to true, found("$work:$alias/tools:$linked"))
    assertEquals(null to true, found("."))
    // A folder on the way that is a link: the git is started by where the link led when it was looked at.
    val way = Files.createSymbolicLink(dir.resolve("way"), own.parent)
    assertEquals(own.toString() to false, found(way.toString()))
    // The same search path gives another folder the git that lies in the first one.
    assertEquals(inside.toString() to false, found("${inside.parent}:${own.parent}", empty))
    // No git: none is found, and none was passed over.
    assertEquals(null to false, found(empty.toString()))
    assertEquals(null to false, found(""))
    assertEquals(null to false, found(null))
    // A folder that is not there has no git.
    assertEquals(null to true, found(own.parent.toString(), dir.resolve("gone")))
    // A link that is given a place in the folder since it was found is passed over from then on.
    val other = program(dir.resolve("bin2"))
    val swap = Files.createDirectories(dir.resolve("swap")).resolve("git")
    Files.createSymbolicLink(swap, other)
    assertEquals(other.toString() to false, found(swap.parent.toString()))
    Files.delete(swap)
    Files.createSymbolicLink(swap, inside)
    assertEquals(null to true, found(swap.parent.toString()))
    // A git that is gone is looked for again.
    assertEquals(own.toString() to false, found("$empty:${own.parent}"))
    Files.delete(own)
    assertEquals(null to false, found("$empty:${own.parent}"))
    val shim = java.nio.file.Path.of("/usr/bin/git")
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing() && Files.isExecutable(shim))
    // The system's own git is started as the git it would become.
    val real = found("/usr/bin").first
    assertTrue(real != null && real != shim.toString() && Files.isExecutable(java.nio.file.Path.of(real)), "$real")
    // Without the program that finds the tools it is started as it is.
    assertEquals(shim.toString(), displayGit(work.toString(), "/usr/bin:$dir", xcrun = dir.resolve("no-xcrun")).path)
  }

  @Test
  fun `a git that is reached through a link is started as the file the link leads to, and never through a link of the folder`() {
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val work = Files.createDirectories(dir.resolve("work"))
    fun program(folder: java.nio.file.Path): java.nio.file.Path {
      val git = Files.writeString(Files.createDirectories(folder).resolve("git"), "#!/bin/sh\n")
      git.toFile().setExecutable(true)
      return git
    }
    fun link(at: java.nio.file.Path, to: java.nio.file.Path): java.nio.file.Path = Files.createSymbolicLink(Files.createDirectories(at.parent).resolve(at.fileName), to)
    fun found(path: String?) = displayGit(work.toString(), path).let { it.path to it.refused }
    val trusted = program(dir.resolve("trusted"))
    val inside = program(work.resolve("tools"))
    // A link that leads on through a link of the folder: the folder can give that link another place at any time.
    link(work.resolve("tool"), trusted)
    val through = link(dir.resolve("opt/git"), work.resolve("tool"))
    assertEquals(null to true, found(through.parent.toString()))
    // A link of the folder that the search path names itself, and a folder of the search path that is a link of the folder.
    assertEquals(null to true, found(link(work.resolve("bin/git"), trusted).parent.toString()))
    assertEquals(null to true, found(link(work.resolve("way"), trusted.parent).toString()))
    // The next git of the search path is taken then.
    assertEquals(trusted.toString() to false, found("${through.parent}:${trusted.parent}"))
    // Links that all lie outside the folder: the file they lead to is started, not a link.
    val middle = link(dir.resolve("middle/tool"), trusted)
    val outside = link(dir.resolve("opt2/git"), java.nio.file.Path.of("../middle/tool"))
    assertEquals(trusted.toString() to false, found(outside.parent.toString()))
    // A link on the way that is given a place in the folder is found the next time.
    Files.delete(middle)
    link(middle, inside)
    assertEquals(null to true, found(outside.parent.toString()))
    // The same file again, now through a link of the folder.
    Files.delete(middle)
    link(middle, work.resolve("tool"))
    assertEquals(null to true, found(outside.parent.toString()))
    // Links that lead round in a circle lead to no git.
    Files.delete(middle)
    link(middle, outside)
    assertEquals(null to false, found(outside.parent.toString()))
    // A folder of the search path is gone through as the system goes through it: a link first, then `..` from where it leads.
    val deep = program(dir.resolve("deep/bin"))
    program(dir.resolve("up/bin"))
    Files.createDirectories(dir.resolve("deep/version"))
    link(dir.resolve("up/alias"), dir.resolve("deep/version"))
    assertEquals(deep.toString() to false, found("$dir/up/alias/../bin"))
    val shim = java.nio.file.Path.of("/usr/bin/git")
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing() && Files.isExecutable(shim))
    // A link of the folder to the system's own git is a link of the folder, whatever git that one becomes.
    assertEquals(null to true, found(link(work.resolve("system/git"), shim).parent.toString()))
    val real = found(link(dir.resolve("system/git"), shim).parent.toString())
    assertTrue(real.first != null && real.first != shim.toString() && !real.second, "$real")
  }

  @Test
  fun `a git whose path goes through the folder is passed over, and a git is started by its path without a step back`() {
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val work = Files.createDirectories(dir.resolve("base/work"))
    Files.createDirectories(work.resolve("step"))
    fun program(folder: java.nio.file.Path): java.nio.file.Path {
      val git = Files.writeString(Files.createDirectories(folder).resolve("git"), "#!/bin/sh\n")
      git.toFile().setExecutable(true)
      return git
    }
    fun found(path: String?) = displayGit(work.toString(), path).let { it.path to it.refused }
    val trusted = program(dir.resolve("base/trusted"))
    val other = program(dir.resolve("other"))
    // No link is on the way now. The folder can make `step` a link at any time, and the path then leads elsewhere.
    assertEquals(null to true, found("$work/step/../../trusted"))
    assertEquals(null to true, found("$work/../trusted"))
    assertEquals(other.toString() to false, found("$work/step/../../trusted:${other.parent}"))
    // A step back outside the folder: the git is started by the path that has none.
    assertEquals(trusted.toString() to false, found("${other.parent}/../base/trusted"))
    assertEquals(trusted.toString() to false, found("${trusted.parent}/./"))
    // A step back from where a link of the folder leads is a step in what the folder names.
    Files.createSymbolicLink(work.resolve("away"), other.parent)
    assertEquals(null to true, found("$work/away/../base/trusted"))
  }

  @Test
  fun `a git that is a link into another folder is started as the file there, and commands that show something work`() {
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val repo = j3.worktrees.gitRepo(dir.resolve("repo"))
    Files.writeString(repo.resolve("README.md"), "changed\n")
    Files.writeString(repo.resolve("new.txt"), "new\n")
    fun shows() {
      val status = showGit(repo.toString(), "status", "--porcelain=v1", "-z")
      assertTrue(status.ok, status.errors)
      assertEquals(listOf(" M README.md", "?? new.txt"), status.fields())
      val diff = showGit(repo.toString(), "diff", "--no-ext-diff", "--no-textconv")
      assertTrue(diff.ok && "+changed" in diff.output, diff.errors + diff.output)
      val show = showGit(repo.toString(), "show", "--no-ext-diff", "--no-textconv", "--format=%s", "HEAD")
      assertTrue(show.ok && show.output.startsWith("initial") && "+hello" in show.output, show.errors + show.output)
      assertEquals(listOf("README.md"), gitFields(repo.toString(), 5, "ls-files", "-z"))
    }
    // The git of this system, as the search path of this process names it.
    val real = displayGit(repo.toString()).path
    assertTrue(real != null && real == java.nio.file.Path.of(real).toRealPath().toString(), "$real")
    shows()
    // As Homebrew has it: `bin/git` is a link to the file of one version. The file here becomes the git of this system.
    val cellar = Files.createDirectories(dir.resolve("Cellar/git/2.0/bin")).resolve("git")
    Files.writeString(cellar, "#!/bin/sh\nexec '$real' \"\$@\"\n")
    cellar.toFile().setExecutable(true)
    val bin = Files.createDirectories(dir.resolve("homebrew/bin"))
    Files.createSymbolicLink(bin.resolve("git"), java.nio.file.Path.of("../../Cellar/git/2.0/bin/git"))
    try {
      searchPathForGit = bin.toString()
      assertEquals(cellar.toString(), displayGit(repo.toString()).path)
      shows()
    }
    finally {
      searchPathForGit = null
    }
  }

  @Test
  fun `a command that only shows something never runs a git of the folder it looks at`() {
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing(), "this system cannot keep a command from starting a process")
    val dir = Files.createTempDirectory("j3-git").toRealPath()
    val work = Files.createDirectories(dir.resolve("work"))
    val empty = Files.createDirectories(dir.resolve("empty"))
    val marker = dir.resolve("ran")
    // Written by the shell itself: under the limit a script can still do that.
    val planted = Files.writeString(work.resolve("git"), "#!/bin/sh\n: > '$marker'\n")
    planted.toFile().setExecutable(true)
    try {
      // The search path names the folder a command runs in, and then the folder itself.
      for (path in listOf(".:$empty", ":$empty", "$work:$empty")) {
        searchPathForGit = path
        val shown = showGit(work.toString(), "--version")
        assertFalse(shown.ok, path)
        assertEquals(NOT_ALONE, shown.errors, path)
        assertEquals(null, gitFields(work.toString(), 5, "--version"), path)
        assertFalse(Files.exists(marker), "the git of the folder was started with the search path $path")
      }
      // A folder inside the work folder, as a submodule is: a file of the work folder is no git for it either.
      val sub = Files.createDirectories(work.resolve("sub"))
      searchPathForGit = "$work:$empty"
      assertEquals(NOT_ALONE, showGit(sub.toString(), "--version", folder = work.toString()).errors)
      assertFalse(Files.exists(marker), "the git of the work folder was started for a folder inside it")
      // No git anywhere: nothing runs, and that is not an answer.
      searchPathForGit = empty.toString()
      org.junit.jupiter.api.Assertions.assertThrows(GitUnavailable::class.java) { showGit(work.toString(), "--version") }
      org.junit.jupiter.api.Assertions.assertThrows(GitUnavailable::class.java) { gitFields(work.toString(), 5, "--version") }
      // The git of the folder is passed over for the next one of the search path.
      searchPathForGit = "$work:$empty:${System.getenv("PATH")}"
      assertTrue(showGit(work.toString(), "--version").output.startsWith("git version"))
      assertEquals(emptyList<String>(), gitFields(work.toString(), 5, "--version"))
    }
    finally {
      searchPathForGit = null
    }
    assertFalse(Files.exists(marker))
  }

  @Test
  fun `git that is not installed is told apart from a failure, also for a command that only shows something`() {
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing())
    val dir = Files.createTempDirectory("j3-git").toString()
    org.junit.jupiter.api.Assertions.assertThrows(GitUnavailable::class.java) { runProcess(dir, listOf("j3-no-such-program", "x"), timeoutSeconds = 10, alone = true) }
  }

  @Test
  fun `a command that ends while something holds its errors open still says how it ended`() = j3.withTempHome { home ->
    val dir = Files.createDirectories(home.resolve("errors"))
    // The command ends at once. What it started holds the errors open, and not the output. No read waits for it.
    // It ends before the first look: on a busy machine a look can see what it started, and that is another case.
    val started = System.currentTimeMillis()
    val run = runProcess(dir.toString(), listOf("/bin/sh", "-c", "sleep 3 >/dev/null & exit 1"), timeoutSeconds = 30, readerWaitMs = 300, firstLookMs = 2_000)
    assertTrue(System.currentTimeMillis() - started < 2_000)
    assertFalse(run.ok)
    assertEquals(1, run.exit)
    assertEquals(1, runProcess(dir.toString(), listOf("/bin/sh", "-c", "echo no >&2; exit 1"), timeoutSeconds = 30).exit)
  }

  @Test
  fun `a turn lists the filters once for its commands in its folder, and a command outside it lists them itself`() = j3.withTempHome { home ->
    org.junit.jupiter.api.Assumptions.assumeTrue(startsNothing(), "this system cannot keep a command from starting a process")
    val repo = j3.worktrees.gitRepo(home.toRealPath().resolve("repo")).toString()
    val other = j3.worktrees.gitRepo(home.toRealPath().resolve("other")).toString()
    val listed = java.util.Collections.synchronizedList(ArrayList<String>())
    listingFilters = { dir, list -> if (dir == repo || dir == other) listed += dir; list() }
    try {
      val kept = gitTurn(repo) { turn ->
        assertTrue(turn.isRepository)
        assertEquals(repo, turn.topLevel)
        assertTrue(showGit(repo, "rev-parse", "HEAD", turn = turn).ok)
        assertTrue(showGit(repo, "status", "--porcelain", turn = turn).ok)
        assertEquals(listOf(repo), listed.toList())
        // Another folder, or settings of the caller's own, are listed for that command.
        assertTrue(showGit(other, "rev-parse", "HEAD", turn = turn).ok)
        assertTrue(showGit(repo, "rev-parse", "HEAD", extraEnvironment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null"), turn = turn).ok)
        assertEquals(listOf(repo, other, repo), listed.toList())
        turn
      }
      // Nothing of a turn that is over is used: the next command lists the filters again.
      assertTrue(showGit(repo, "rev-parse", "HEAD", turn = kept).ok)
      assertEquals(listOf(repo, other, repo, repo), listed.toList())
      // A folder inside a repository is not the top of a checkout.
      val inside = Files.createDirectories(java.nio.file.Path.of(repo, "inside")).toString()
      gitTurn(inside) { turn -> assertFalse(turn.isRepository) }
    }
    finally {
      listingFilters = null
    }
  }

  @Test
  fun `a command whose filters could start a program lists the filters itself, also in a turn`() = j3.withTempHome { home ->
    val repo = j3.worktrees.gitRepo(home.toRealPath().resolve("repo")).toString()
    gitTurn(repo) { turn ->
      assertTrue(turn.covers(repo, repo, emptyMap(), contained = true))
      // Without the limit a filter written since the listing could start: each command lists the filters again.
      assertFalse(turn.covers(repo, repo, emptyMap(), contained = false))
    }
  }

  @Test
  fun `a turn that is over answers nothing, whether it was asked before or not`() = j3.withTempHome { home ->
    val repo = j3.worktrees.gitRepo(home.toRealPath().resolve("repo")).toString()
    val asked = gitTurn(repo) { turn ->
      assertTrue(turn.isRepository)
      assertEquals(repo, turn.topLevel)
      assertTrue(turn.settings() != null)
      turn
    }
    val unasked = gitTurn(repo) { turn -> turn }
    for (turn in listOf(asked, unasked)) {
      for (answer in listOf<() -> Any?>({ turn.isRepository }, { turn.topLevel }, { turn.settings() })) {
        val thrown = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) { answer() }
        assertEquals("git turn used after it ended", thrown.message)
      }
    }
  }

  @Test
  fun `the search for git passes over a guarded folder of the home folder`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    // A temporary folder stands in for the home folder.
    val root = dir.toRealPath()
    val home = root.resolve("me")
    val work = java.nio.file.Files.createDirectories(root.resolve("work"))
    for (folder in listOf(home.resolve("Documents/bin"), root.resolve("b"))) {
      java.nio.file.Files.createDirectories(folder)
      java.nio.file.Files.writeString(folder.resolve("git"), "#!/bin/sh\n").toFile().setExecutable(true)
    }
    val found = displayGit(work.toString(), "${home.resolve("Documents/bin")}:${root.resolve("b")}", xcrun = root.resolve("no-xcrun"), home = home.toString())
    assertEquals(root.resolve("b/git").toString(), found.path)
  }
}
