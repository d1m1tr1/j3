package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.agents.AGENT_UPDATES
import j3.agents.AgentDefinitions
import j3.settings.AgentCheck
import j3.settings.AgentProgram
import j3.settings.AgentStatesService
import j3.settings.AgentUpdatesService
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/*
 * The dev commands of part 15d, `p15 <name>`: each runs in the dev home only and says one line, at its end.
 */

/** On the UI thread, also while a modal window is open: the update's window is one. */
private val ANY_EDT = Dispatchers.EDT + ModalityState.any().asContextElement()

/**
 * A fake CLI of the dev home: its `--help` lists `update`, its `--version` says the version in a file beside it, and
 * `update` waits [slowS] seconds, prints a few lines, writes [after] there (when [exit] is 0) and exits with [exit].
 * [more] are further cases of its `case` (the ACP words of `agy`). It downloads and installs nothing.
 */
private fun fakeUpdateCli(dir: Path, name: String, before: String, after: String, exit: Int, slowS: Int, more: String = ""): Path {
  val version = dir.resolve("$name.version")
  Files.writeString(version, before + "\n")
  val program = dir.resolve(name)
  val done = if (exit == 0) "echo '$after' > '$version'; echo 'Installed $after.'" else "echo 'Could not reach the update server.'"
  // Line by line: the first line must be the very first of the file, or no terminal starts it.
  val update = "  update) echo 'Checking for updates…'; sleep $slowS; " + (if (exit == 0 && before != after) "echo 'Downloading $after…'; " else "") + "$done; exit $exit;;"
  val lines = listOf("#!/bin/sh", "case \"$*\" in", "  --version) cat '$version';;", "  --help) printf 'Usage: $name [command]\\n\\nCommands:\\n  update    Update the CLI\\n';;", update) +
              more.lines().filter { it.isNotBlank() } + listOf("esac")
  Files.writeString(program, lines.joinToString("\n", postfix = "\n"))
  program.toFile().setExecutable(true)
  return program
}

private suspend fun draw(component: java.awt.Component, file: Path): String = withContext(ANY_EDT) {
  com.intellij.util.ui.UIUtil.uiTraverser(component).forEach { it.doLayout() }
  val image = BufferedImage(component.width.coerceAtLeast(1), component.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  component.paint(graphics)
  graphics.dispose()
  withContext(Dispatchers.IO) { ImageIO.write(image, "png", file.toFile()) }
  "${file.fileName}=${image.width}x${image.height}"
}

/**
 * `p15 agent-update` (board `AgentUpdate`, sections 1–4): fake `claude`, `codex` and `agy` in the dev home (each
 * lists `update` in its help and changes the version it reports when it updates; `claude`'s update fails, `codex`'s
 * finds nothing newer), held as the programs of Settings › Agents. The page is drawn (1), Antigravity's Update is
 * pressed and the row and the terminal are drawn while it runs (2), Codex's and Claude's are pressed in turn, and
 * the page is drawn once all three ended (3). Then two Claude Code threads are marked working and the row is drawn
 * (4); a Replay thread started while a Replay update runs says what it waits for. No real CLI is updated, no agent
 * is sent a prompt, and the fakes, the held programs and the marks are taken back at the end.
 */
internal suspend fun p15AgentUpdate(project: Project, remember: (String) -> Unit): String {
  val home = J3Paths.home()
  val dir = home.resolve("p15-update-fakes")
  val acp = "  'acp --help') printf 'Usage: agy acp [flags]\\n\\nStart the Agent Client Protocol (ACP) stdio server\\n';;\n" +
            "  acp) read line; echo '{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":1,\"agentInfo\":{\"name\":\"Antigravity ACP Server\",\"version\":\"1.5.22\"}}}'; sleep 30;;"
  val fakes = withContext(Dispatchers.IO) {
    Files.createDirectories(dir)
    mapOf(
      "claude" to fakeUpdateCli(dir, "claude", "2.1.334", "2.1.334", exit = 1, slowS = 2),
      "codex" to fakeUpdateCli(dir, "codex", "0.48", "0.48", exit = 0, slowS = 2),
      "antigravity" to fakeUpdateCli(dir, "agy", "1.5.22", "1.5.23", exit = 0, slowS = 4, more = acp),
    )
  }
  val statesService = AgentStatesService.getInstance()
  val states = statesService.states
  val updates = AgentUpdatesService.getInstance()
  val sessions = j3.sessions.ThreadSessions.getInstance()
  val marked = ArrayList<String>()
  val dialog = withContext(Dispatchers.EDT) { j3.settings.J3SettingsDialog(project, j3.settings.SettingsPage.AGENTS).also { it.window.pack() } }
  fun asking() = states.checks.value.values.any { it is AgentCheck.Checking || it is AgentCheck.Fetching }
  suspend fun settle() {
    delay(800)
    withTimeoutOrNull(40_000) { while (asking()) delay(300) }
    delay(700)
  }
  suspend fun page(name: String): String {
    // A Compose page measures itself when it is first drawn: the first drawing is for that, the picture is the second.
    draw(dialog.rootPane, home.resolve(name))
    delay(500)
    return draw(dialog.rootPane, home.resolve(name))
  }
  fun row(id: String): j3.settings.AgentsPageRow {
    val entry = j3.agents.AGENT_CATALOG.first { it.id == id }
    return j3.settings.catalogPageRow(
      entry, AgentDefinitions.byId(id)?.name ?: entry.name, states.checks.value[id], states.clis.value[id], emptySet(),
      update = updates.updates.value[id], working = j3.settings.workingByAgent()[id] ?: 0, home = System.getProperty("user.home"),
    )
  }
  fun said(id: String): String = row(id).let { r -> "$id='${r.words}' ${r.tone} ${r.actions.map { "${it.label}${if (it.enabled) "" else "(off)"}${if (it.primary) "(blue)" else ""}${it.tip?.let { t -> "[$t]" } ?: ""}" }}" }
  suspend fun press(id: String, name: String): String {
    val cli = states.clis.value[id] ?: return "$id: no program"
    val program = cli.path ?: return "$id: no program"
    // Never a real CLI: only the fakes of this command are updated.
    if (!Path.of(program).startsWith(dir) || !cli.updates) return "$id: not a fake, nothing was pressed ($program)"
    withContext(Dispatchers.EDT) { updates.start(project, null, id, name, program, cli.version) { j3.settings.workingByAgent()[id] ?: 0 } }
    return "pressed"
  }
  suspend fun ended(id: String): Boolean = withTimeoutOrNull(30_000) { while (updates.updates.value[id] !is j3.settings.UpdateRun.Ended) delay(200); true } ?: false
  suspend fun closeTerminal(id: String) = withContext(ANY_EDT) { updates.terminalOf(id)?.window?.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
  try {
    statesService.held = fakes.map { (id, path) -> AgentProgram(id, path.toString()) }
    states.refresh(anew = true)
    settle()
    val one = page("p15-update-1-rows.png")
    val rows1 = listOf("claude", "codex", "antigravity", "gemini").map(::said)
    // 2: Antigravity's Update, while its terminal runs.
    val pressed = press("antigravity", "Antigravity")
    delay(1_800)
    val two = page("p15-update-2-row.png")
    val rows2 = said("antigravity")
    val terminal = updates.terminalOf("antigravity")?.window?.window?.let { draw(it, home.resolve("p15-update-2-terminal.png")) }
    val agyEnded = ended("antigravity")
    delay(1_200)
    val terminalEnd = updates.terminalOf("antigravity")?.window?.window?.let { draw(it, home.resolve("p15-update-2-terminal-ended.png")) }
    val exitShown = updates.terminalOf("antigravity")?.exit
    closeTerminal("antigravity")
    // 3: Codex finds nothing newer, Claude's update fails.
    val codex = press("codex", "Codex")
    val codexEnded = ended("codex")
    delay(800)
    closeTerminal("codex")
    val claude = press("claude", "Claude Code")
    val claudeEnded = ended("claude")
    delay(1_200)
    val claudeTerminal = updates.terminalOf("claude")?.window?.window?.let { draw(it, home.resolve("p15-update-3-terminal-failed.png")) }
    closeTerminal("claude")
    settle()
    val three = page("p15-update-3-after.png")
    val rows3 = listOf("antigravity", "codex", "claude").map(::said)
    // Open terminal shows the failed update's terminal again.
    withContext(Dispatchers.EDT) { updates.open(null, "claude") }
    delay(1_200)
    val reopened = updates.terminalOf("claude")?.window != null
    closeTerminal("claude")
    // 4: two Claude Code threads working: Update waits for them.
    repeat(2) {
      val thread = withContext(Dispatchers.IO) { sessions.store.create(home.toString(), "claude", null, "Working on paste ${it + 1}") }
      remember(thread.id)
      marked += thread.id
      sessions.store.update(thread.id) { t -> t.copy(state = ThreadState.WORKING) }
    }
    delay(1_000)
    val four = page("p15-update-4-working.png")
    val rows4 = said("claude")
    for (id in marked) sessions.store.update(id) { t -> t.copy(state = ThreadState.IDLE) }
    // A Replay thread started while a Replay update runs: it waits, and says what for.
    val replay = withContext(Dispatchers.IO) { sessions.store.create(home.toString(), AgentDefinitions.replay.id, null, "Starts during an update") }
    remember(replay.id)
    AGENT_UPDATES.begin(AgentDefinitions.replay.id)
    val waited = try {
      sessions.get(replay.id).start("count")
      delay(1_500)
      val notice = sessions.store.transcript(replay.id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
      val answeredMeanwhile = sessions.store.transcript(replay.id).any { it is TranscriptItem.AgentMessage }
      AGENT_UPDATES.end(AgentDefinitions.replay.id)
      val answered = withTimeoutOrNull(15_000) { while (sessions.store.transcript(replay.id).none { it is TranscriptItem.AgentMessage }) delay(100); true } ?: false
      "notices=$notice answeredMeanwhile=$answeredMeanwhile answeredAfter=$answered"
    }
    finally {
      AGENT_UPDATES.end(AgentDefinitions.replay.id)
    }
    return "$one rows1=$rows1 | pressed=$pressed $two row2=[$rows2] $terminal agyEnded=$agyEnded $terminalEnd exit=$exitShown | codex=$codex/$codexEnded claude=$claude/$claudeEnded " +
           "$claudeTerminal $three rows3=$rows3 reopened=$reopened | $four row4=[$rows4] | thread: $waited"
  }
  finally {
    for (id in listOf("antigravity", "codex", "claude")) closeTerminal(id)
    for (id in marked) sessions.store.update(id) { t -> t.copy(state = ThreadState.IDLE) }
    withContext(Dispatchers.EDT) { dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
    statesService.held = null
    states.refresh(anew = true)
    withContext(Dispatchers.IO) { dir.toFile().deleteRecursively() }
  }
}

/**
 * `p15 files-states` (board `FilesStates`, sections 1–4): the row of tabs `All | Changed 0` after a click (no ring)
 * and reached by the keyboard (the thin ring), then the list's states, each 330 wide as the board draws them:
 * Files reading, Changes reading, an empty Changed, and a failed read with Try again. Drawn to
 * `p15-files-states.png`. The line says what each part says. Nothing is read and no agent runs.
 */
internal suspend fun p15FilesStates(pictures: Path): String = withContext(ANY_EDT) {
  val clicked = j3.ui.J3Tabs {}.apply { show(listOf(j3.ui.TabWord("All"), j3.ui.TabWord("Changed", 0)), 1); pressedByPointer(); ringForDev = true }
  val keyed = j3.ui.J3Tabs {}.apply { show(listOf(j3.ui.TabWord("All"), j3.ui.TabWord("Changed", 0)), 1); ringForDev = true }
  val counting = j3.ui.J3Tabs {}.apply { show(listOf(j3.ui.TabWord("All"), j3.ui.TabWord("Changed", countText = j3.ui.right.countShown(0, readEnded = false))), 1) }
  val root = j3.ui.right.rootRow("j3", System.getProperty("user.home") + "/XcodeProjects/j3", System.getProperty("user.home"))
  val states = listOf(
    j3.ui.right.listShown(false, 200, 0, null, j3.ui.right.Reading.CHANGES, "j3") to root,
    j3.ui.right.listShown(false, 200, 0, null, j3.ui.right.Reading.SINCE_START, "j3") to null,
    j3.ui.right.listShown(true, 0, 0, null, j3.ui.right.Reading.CHANGES, "j3") to root,
    j3.ui.right.listShown(true, 0, 0, "Changes could not be read: git did not answer in 30 s.", j3.ui.right.Reading.CHANGES, "j3") to root,
  )
  val views = states.map { (shown, row) -> j3.ui.right.ReadingView(if (row == null) 10 else 24) {}.also { it.show(shown, row) } }
  val sheet = javax.swing.JPanel().apply {
    layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
    background = j3.ui.J3Colors.panel
    border = com.intellij.util.ui.JBUI.Borders.empty(16)
    fun line(c: javax.swing.JComponent) = add(javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 6)).apply { isOpaque = false; add(c) })
    line(clicked); line(keyed); line(counting)
    for (view in views) add(view.apply { alignmentX = 0f; border = javax.swing.BorderFactory.createCompoundBorder(javax.swing.BorderFactory.createLineBorder(j3.ui.J3Colors.line), com.intellij.util.ui.JBUI.Borders.empty(4, 0)) })
  }
  val holder = javax.swing.JWindow().apply { contentPane.add(sheet); setSize(380, 640); addNotify(); validate() }
  try {
    delay(300)
    val drawn = draw(sheet, pictures.resolve("p15-files-states.png"))
    "$drawn clicked=${clicked.ringWhenFocused()} keyed=${keyed.ringWhenFocused()} count=${counting.said()} states=${views.map { it.said }}"
  }
  finally {
    holder.dispose()
  }
}
