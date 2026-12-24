package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import j3.J3Paths
import j3.agents.AgentLooks
import j3.agents.AgentPrograms
import j3.agents.AgentProgramFinder
import j3.agents.gateId
import j3.sessions.ThreadSessions
import j3.settings.AgentCheck
import j3.settings.AgentNoticesService
import j3.settings.AgentStatesService
import j3.settings.AgentUpdatesService
import j3.settings.AgentVersionsDev
import j3.settings.AgentVersionsService
import j3.settings.J3SettingsService
import j3.settings.UpdateStart
import j3.settings.cli
import j3.threads.TranscriptItem
import j3.ui.chat.ThreadEditor
import j3.ui.chat.ThreadFiles
import j3.ui.chat.VersionLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path

private const val AGENT = "opencode"
private const val NAME = "OpenCode"
private const val PLACE = "https://opencode.ai/update/api/latest/cli/npm"

/**
 * A fake OpenCode in a folder of the dev home, where its installer would put it. It speaks the agent protocol: it answers each message
 * with its version, and holds the turn of a message with the word `hold` until [letGo]. Its `update` writes the next version, or fails.
 */
private class FakeOpenCode(val dir: Path) {
  val home: Path = Files.createDirectories(dir.resolve("home"))
  val folder: Path = Files.createDirectories(home.resolve(".opencode/bin"))
  private val program = folder.resolve(AGENT)
  private val empty = Files.createDirectories(dir.resolve("bin"))

  /** The folder of the program is on the PATH of the login shell; j3 hears of it when it asks the shell again. */
  @Volatile var inShell = false
  @Volatile private var known = false
  fun env(): Map<String, String> = mapOf("PATH" to (if (known) "$empty:$folder" else "$empty"), "HOME" to "$home")
  fun askShell() { if (inShell) known = true }

  init {
    Files.writeString(dir.resolve("agent.pl"), """
      use strict; use JSON::PP; ${'$'}| = 1;
      my (${'$'}d, ${'$'}v) = @ARGV;
      sub note { open(my ${'$'}f, '>>', "${'$'}d/agent.log"); print ${'$'}f "@_\n"; close ${'$'}f }
      sub out { print encode_json(${'$'}_[0]), "\n" }
      note("start ${'$'}v");
      while (my ${'$'}line = <STDIN>) {
        my ${'$'}m = eval { decode_json(${'$'}line) } or next;
        my ${'$'}k = ${'$'}m->{method}; next unless defined ${'$'}k && defined ${'$'}m->{id};
        my ${'$'}r = {};
        if (${'$'}k eq 'initialize') { ${'$'}r = { protocolVersion => 1, agentCapabilities => { loadSession => JSON::PP::true, sessionCapabilities => { resume => {} } }, agentInfo => { name => 'OpenCode', version => ${'$'}v }, authMethods => [] } }
        elsif (${'$'}k eq 'session/new') { ${'$'}r = { sessionId => "s-${'$'}${'$'}" }; note('new') }
        elsif (${'$'}k eq 'session/load') { note('load') }
        elsif (${'$'}k eq 'session/prompt') {
          my ${'$'}text = join(' ', map { ${'$'}_->{text} // '' } @{${'$'}m->{params}{prompt}});
          note('prompt');
          if (${'$'}text =~ /hold/) { my ${'$'}n = 0; while (!-e "${'$'}d/go" && ${'$'}n++ < 600) { select(undef, undef, undef, 0.1) } }
          out({ jsonrpc => '2.0', method => 'session/update', params => { sessionId => ${'$'}m->{params}{sessionId}, update => { sessionUpdate => 'agent_message_chunk', content => { type => 'text', text => "Answer of ${'$'}v." } } } });
          ${'$'}r = { stopReason => 'end_turn' };
        }
        out({ jsonrpc => '2.0', id => ${'$'}m->{id}, result => ${'$'}r });
      }
    """.trimIndent())
    Files.writeString(program, """
      #!/bin/sh
      d='$dir'
      case "${'$'}*" in
        --version) /bin/cat "${'$'}d/version";;
        --help) printf 'Usage: opencode [command]\n\nCommands:\n  update    Update the CLI\n  acp       Start the ACP server\n';;
        'acp --help') printf 'Usage: opencode acp [flags]\n';;
        update) echo run >> "${'$'}d/update.log"; echo 'This is a fake update. It downloads nothing.'; /bin/sleep 5
          if [ -e "${'$'}d/fails" ]; then echo 'Could not reach the update server.'; exit 1; fi
          /bin/cp "${'$'}d/next" "${'$'}d/version"; echo 'Updated.';;
        acp) exec /usr/bin/perl "${'$'}d/agent.pl" "${'$'}d" "${'$'}(/bin/cat "${'$'}d/version")";;
        *) exit 2;;
      esac
    """.trimIndent() + "\n")
    check(program.toFile().setExecutable(true))
    has("2.6.0")
  }

  fun has(version: String) { Files.writeString(dir.resolve("version"), "$version\n") }
  fun next(version: String) { Files.writeString(dir.resolve("next"), "$version\n") }
  fun fails(on: Boolean) { dir.resolve("fails").let { if (on) Files.writeString(it, "") else Files.deleteIfExists(it) } }
  fun letGo(on: Boolean = true) { dir.resolve("go").let { if (on) Files.writeString(it, "") else Files.deleteIfExists(it) } }
  fun lines(name: String): List<String> = dir.resolve(name).let { if (Files.exists(it)) Files.readAllLines(it) else emptyList() }
}

/**
 * The second part of `versions-run` (#90, dev home only): threads with a fake agent, in the real app, through the real stores, gate,
 * window and terminal. Its program is missing and the message comes back; it is found in a folder that is new on the login PATH; a new version
 * is said, after one request; `Update` waits for another thread, and then runs; a message meanwhile waits and goes to the new version, which
 * takes the session up; an update that fails; × and a higher version. No real program is started, no address is asked, and no real agent gets a message.
 */
internal suspend fun versionsThreads(project: Project, remember: (String) -> Unit, say: (String) -> Unit): String {
  val sessions = ThreadSessions.getInstance()
  val versions = AgentVersionsService.getInstance()
  val updates = AgentUpdatesService.getInstance()
  val states = AgentStatesService.getInstance()
  val notices = AgentNoticesService.getInstance()
  val settings = J3SettingsService.getInstance()
  val dir = withContext(Dispatchers.IO) { Files.createTempDirectory(J3Paths.home(), "versions-threads").toRealPath() }
  val fake = withContext(Dispatchers.IO) { FakeOpenCode(dir) }
  if (AgentPrograms.forTest != null || AgentVersionsDev.answers != null) return "refused: another run has its programs in the app"
  // Put back at the end as it was: no look at the user's program is begun for that.
  val readyBefore = states.book.all.value[AGENT]
  val lookBefore = settings.values.value.agentVersionLook
  val fetchesBefore = AgentVersionsDev.realFetches.get()
  var wrong = 0
  var steps = 0
  val threads = ArrayList<String>()

  suspend fun open(title: String): Pair<String, ThreadEditor> {
    val id = sessions.store.create(J3Paths.workspace().toString(), AGENT, null, title).id
    remember(id)
    threads += id
    val file = project.service<ThreadFiles>().file(id)
    val editor = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(file, true).filterIsInstance<ThreadEditor>().first() }
    waitForThis("the tab has read its thread") { !editor.stateForDev.loading }
    return id to editor
  }
  fun answers(id: String) = sessions.store.transcript(id).filterIsInstance<TranscriptItem.AgentMessage>().map { it.text }
  fun asked(id: String) = sessions.store.transcript(id).count { it is TranscriptItem.UserMessage }
  suspend fun idle(id: String) = waitForThis("the turn is over") { !sessions.get(id).busy }
  fun line(tab: ThreadEditor) = tab.versionLineForDev?.text
  suspend fun line(tab: ThreadEditor, text: String) = waitForThis("the line '$text'", { "it is '${line(tab)}'" }) { line(tab) == text }
  suspend fun shot(tab: ThreadEditor, name: String) = inBothThemes { theme -> draw(tab.component, J3Paths.home().resolve("dev-frame-versions-run-$name-$theme.png")) }

  /** Presses [link] of the line; [NotTheStandIn] when it is not for the fake. */
  suspend fun press(tab: ThreadEditor, link: VersionLink) = withContext(ANY_EDT) {
    val update = tab.versionLineForDev?.update
    if (AgentPrograms.finder !== AgentPrograms.forTest || update == null || !Path.of(update.program.mark.realPath).startsWith(dir)) throw NotTheStandIn()
    tab.versionActionForDev(link)
  }
  suspend fun closeTerminal() {
    waitForThis("the window of the update is open") { withContext(ANY_EDT) { updates.terminalOf(AGENT)?.window?.isShowing == true } }
    withContext(ANY_EDT) { updates.terminalOf(AGENT)?.window?.close(DialogWrapper.CANCEL_EXIT_CODE) }
  }
  suspend fun step(name: String, body: suspend () -> List<String?>) {
    steps++
    val problems = try {
      body().filterNotNull()
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: NotTheStandIn) {
      throw e
    }
    catch (e: Exception) {
      listOf("${e.javaClass.simpleName}: ${e.message}")
    }
    if (problems.isNotEmpty()) wrong++
    say("$name: " + if (problems.isEmpty()) "ok" else problems.joinToString("; "))
  }

  try {
    AgentPrograms.forTest = AgentProgramFinder(fake::env, askAgain = { fake.askShell() }, book = { states.book }, home = "${fake.home}", onlyIn = dir)
    AgentVersionsDev.home = "${fake.home}"
    AgentVersionsDev.managedDir = "$dir"
    AgentVersionsDev.answers = mapOf(PLACE to """{"version":"2.6.7"}""")
    notices.looksForDev = AgentLooks(dir.resolve("agent-versions.json"))
    settings.change { it.copy(agentVersionLook = true) }
    notices.notices.forgetForDev(AGENT)
    val before = versions.versions.requests[AGENT] ?: 0
    fun requests() = (versions.versions.requests[AGENT] ?: 0) - before
    val (id, tab) = open("A fake agent")
    val session = sessions.get(id)

    step("the program is missing, and the message comes back") {
      tab.sendForDev("first")
      waitForThis("the line of the failed start") { tab.stateForDev.switchLine?.text == "$NAME was not found on this computer. Your message is back in the box." }
      idle(id)
      listOf("a message is in the chat".takeIf { asked(id) != 0 }, "a request went out".takeIf { requests() != 0 })
    }
    step("it is in a folder that is new on the login PATH, and the message goes; one request, and the new version is said") {
      fake.inShell = true
      tab.sendForDev("first")
      waitForThis("the answer") { answers(id) == listOf("Answer of 2.6.0.") }
      idle(id)
      // The start found the folder, after the press: the next message has a program to look for.
      tab.sendForDev("again")
      waitForThis("the next answer") { answers(id).size == 2 }
      idle(id)
      line(tab, "$NAME 2.6.7 is out. You have 2.6.0.")
      shot(tab, "out")
      tab.sendForDev("second")
      waitForThis("the second answer") { answers(id).size == 3 }
      idle(id)
      delay(500)
      listOf("requests=${requests()}".takeIf { requests() != 1 }, "links=${tab.versionLineForDev?.links}".takeIf { tab.versionLineForDev?.links != listOf(VersionLink.UPDATE) })
    }
    step("Update waits while another thread works") {
      val (other, second) = open("Another thread")
      val prompts = fake.lines("agent.log").count { it == "prompt" }
      second.sendForDev("hold")
      waitForThis("the other thread works") { fake.lines("agent.log").count { it == "prompt" } > prompts }
      line(tab, "$NAME 2.6.7 is out. You have 2.6.0. Update waits for 1 working thread.")
      val dim = tab.versionLineForDev?.press?.enabled == false
      val offer = tab.versionLineForDev?.update ?: error("no offer")
      val start = updates.start(project, null, offer, threadId = id)
      withContext(Dispatchers.IO) { fake.letGo() }
      idle(other)
      withContext(Dispatchers.IO) { fake.letGo(false) }
      line(tab, "$NAME 2.6.7 is out. You have 2.6.0.")
      listOf("Update can be pressed".takeIf { !dim }, "the press said $start".takeIf { start != UpdateStart.Waits }, "an update ran".takeIf { fake.lines("update.log").isNotEmpty() }, "the other thread says it too".takeIf { line(second) != null })
    }
    step("Update, a message meanwhile, and the new version takes the session up") {
      withContext(Dispatchers.IO) { fake.next("2.6.7") }
      withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<ThreadFiles>().file(id), true) }
      press(tab, VersionLink.UPDATE)
      closeTerminal()
      line(tab, "Updating $NAME…")
      val links = tab.versionLineForDev?.links
      withContext(Dispatchers.EDT) { draw(tab.component, J3Paths.home().resolve("dev-frame-versions-run-updating-now.png")) }
      val prompts = fake.lines("agent.log").count { it == "prompt" }
      tab.sendForDev("third")
      delay(1_000)
      val waited = fake.lines("agent.log").count { it == "prompt" } == prompts
      waitForThis("the answer of the new version") { answers(id).lastOrNull() == "Answer of 2.6.7." }
      idle(id)
      waitForThis("the line is gone") { line(tab) == null }
      listOf(
        "links=$links".takeIf { links != listOf(VersionLink.OPEN_TERMINAL) }, "the message did not wait".takeIf { !waited }, "start=${session.lastStartForDev} version=${session.ranVersion.value?.version}".takeIf { session.lastStartForDev != "resumed" || session.ranVersion.value?.version != "2.6.7" },
        "updates=${fake.lines("update.log").size}".takeIf { fake.lines("update.log").size != 1 },
      )
    }
    /** The newest version is [version] from now on, as the settings hear of it. */
    suspend fun newest(version: String) {
      AgentVersionsDev.answers = mapOf(PLACE to """{"version":"$version"}""")
      versions.versions.look(mapOf(AGENT to (states.book.all.value[AGENT]?.cli ?: error("not known"))), anew = true).join()
    }
    step("an update that fails says so until ×, and the new version is said again") {
      newest("2.6.8")
      tab.sendForDev("fourth")
      idle(id)
      line(tab, "$NAME 2.6.8 is out. You have 2.6.7.")
      withContext(Dispatchers.IO) { fake.fails(true) }
      press(tab, VersionLink.UPDATE)
      closeTerminal()
      line(tab, "The update did not finish (exit 1). The terminal says why.")
      shot(tab, "failed")
      val links = tab.versionLineForDev?.links
      withContext(Dispatchers.EDT) { tab.hideVersionForDev() }
      line(tab, "$NAME 2.6.8 is out. You have 2.6.7.")
      listOf("links=$links".takeIf { links != listOf(VersionLink.OPEN_TERMINAL, VersionLink.TRY_AGAIN) })
    }
    step("× hides a version for all threads and on the disk, and a higher one is said") {
      withContext(Dispatchers.EDT) { tab.hideVersionForDev() }
      waitForThis("it is hidden") { line(tab) == null }
      tab.sendForDev("fifth")
      idle(id)
      delay(500)
      val hidden = line(tab) == null && AgentLooks(dir.resolve("agent-versions.json")).all.value[AGENT]?.hidden == "2.6.8"
      newest("2.6.9")
      tab.sendForDev("sixth")
      idle(id)
      line(tab, "$NAME 2.6.9 is out. You have 2.6.7.")
      listOf("it came back".takeIf { !hidden }, "a real address was asked".takeIf { AgentVersionsDev.realFetches.get() != fetchesBefore })
    }
    say("state: ${versionsState()}")
  }
  catch (e: NotTheStandIn) {
    return "stopped: the line is not for the fake program, and nothing was pressed"
  }
  finally {
    withContext(NonCancellable) {
      withContext(Dispatchers.IO) { fake.letGo() }
      withContext(ANY_EDT) { updates.terminalOf(AGENT)?.window?.close(DialogWrapper.CANCEL_EXIT_CODE) }
      for (each in threads) {
        withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(project.service<ThreadFiles>().file(each)) }
        sessions.close(each)
      }
      withContext(Dispatchers.IO) { sessions.awaitEnded(10_000) }
      settings.change { it.copy(agentVersionLook = lookBefore) }
      // The update ends by itself after 5 s, and is looked at then: until that is over the fakes stay in the place of the real ones.
      val over = withTimeoutOrNull(60_000) { while (updates.updates.value[AGENT] is j3.settings.UpdateRun.Running) delay(100); true } == true
      if (!over) say("the fake update did not end: this app keeps the fake programs until it is closed")
      if (!over) return@withContext
      delay(500)
      // A check that runs still is of the fake, and ends with it.
      withTimeoutOrNull(30_000) { while (states.states.checks.value[AGENT] is AgentCheck.Checking) delay(100) }
      AgentPrograms.versions.forget(AGENT)
      AgentPrograms.forTest = null
      AgentVersionsDev.answers = null
      AgentVersionsDev.home = null
      AgentVersionsDev.managedDir = null
      versions.versions.forget()
      // What takes the answers from the disk runs beside this: it is of the store of the run.
      delay(300)
      notices.looksForDev = null
      notices.notices.forgetForDev(AGENT)
      if (readyBefore != null) states.book.put(readyBefore) else states.book.forget(AGENT)
      withContext(Dispatchers.IO) { dir.toFile().deleteRecursively() }
    }
  }
  return "wrong=$wrong steps=$steps realFetches=${AgentVersionsDev.realFetches.get() - fetchesBefore} folderGone=${!Files.exists(dir)}; a fake agent and a fake update only"
}

private suspend fun waitForThis(what: String, now: () -> String = { "" }, seconds: Int = 40, done: suspend () -> Boolean) {
  check(withTimeoutOrNull(seconds * 1000L) { while (!done()) delay(50); true } == true) { "waited in vain: $what ${now()}" }
}

/**
 * `versions-state` (#90, dev home only), for the trial: for each agent how many requests for a new version went out since j3 started, and for each
 * thread with an agent the version that it runs and whether its last start took the session up. No path and no text.
 */
internal fun versionsState(): String {
  val sessions = ThreadSessions.getInstance()
  val requests = AgentVersionsService.getInstance().versions.requests.toSortedMap()
  val threads = sessions.allForDev().mapNotNull { session -> session.ranVersion.value?.let { ran -> "${session.threadId.take(8)}: ${gateId(ran.agentId)} ${ran.version ?: "not read"} ${session.lastStartForDev}" } }
  return "requests=$requests autoUpdaterOff=${System.getenv("DISABLE_AUTOUPDATER") == "1"} threads=$threads"
}
