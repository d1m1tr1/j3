package j3.dev

import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import j3.J3Paths
import j3.agents.AGENT_GATE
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
 * finds nothing newer), as the programs of Settings › Agents. The page is drawn (1), Antigravity's Update is
 * pressed and the row and the terminal are drawn while it runs (2), Codex's and Claude's are pressed in turn, and
 * the page is drawn once all three ended (3). Then two Claude Code threads are marked working and the row is drawn
 * (4); a Replay thread started while a Replay update runs says what it waits for. No real CLI is updated, no agent
 * is sent a prompt, and the fakes and the marks are taken back at the end.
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
  // The fakes are the programs of these states alone, which the page shows in place of the app's.
  val states = statesService.forPage(fakes.map { (id, path) -> AgentProgram(id, path.toString()) })
  j3.settings.AgentsPageDev.states = states
  val updates = AgentUpdatesService.getInstance()
  val sessions = j3.sessions.ThreadSessions.getInstance()
  val marked = ArrayList<String>()
  val dialog = withContext(Dispatchers.EDT) { j3.settings.J3SettingsDialog(project, j3.settings.SettingsPage.AGENTS).also { it.window.pack() } }
  fun asking() = states.checks.value.values.any { it is AgentCheck.Checking }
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
      entry, AgentDefinitions.byId(id)?.name ?: entry.name, j3.settings.rowCheck(states.book.all.value[id], states.checks.value[id]), states.clis.value[id], emptySet(),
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
    val hold = (AGENT_GATE.begin(j3.agents.ProgramChange.UPDATE, AgentDefinitions.replay.id) as? j3.agents.Begun.Yes)?.hold ?: return "$one: a turn of Replay runs"
    val waited = try {
      sessions.get(replay.id).start("count")
      delay(1_500)
      val notice = sessions.store.transcript(replay.id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
      val answeredMeanwhile = sessions.store.transcript(replay.id).any { it is TranscriptItem.AgentMessage }
      hold.end()
      val answered = withTimeoutOrNull(15_000) { while (sessions.store.transcript(replay.id).none { it is TranscriptItem.AgentMessage }) delay(100); true } ?: false
      "notices=$notice answeredMeanwhile=$answeredMeanwhile answeredAfter=$answered"
    }
    finally {
      hold.end()
    }
    return "$one rows1=$rows1 | pressed=$pressed $two row2=[$rows2] $terminal agyEnded=$agyEnded $terminalEnd exit=$exitShown | codex=$codex/$codexEnded claude=$claude/$claudeEnded " +
           "$claudeTerminal $three rows3=$rows3 reopened=$reopened | $four row4=[$rows4] | thread: $waited"
  }
  finally {
    for (id in listOf("antigravity", "codex", "claude")) closeTerminal(id)
    for (id in marked) sessions.store.update(id) { t -> t.copy(state = ThreadState.IDLE) }
    withContext(Dispatchers.EDT) { dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
    j3.settings.AgentsPageDev.states = null
    states.close()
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
  val views = states.map { (shown, row) -> j3.ui.right.ReadingView(if (row == null) KitSpace.s2 + KitSpace.s0_5 else KitSpace.s6) {}.also { it.show(shown, row) } }
  val sheet = javax.swing.JPanel().apply {
    layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
    background = KitSwing.color(KitColor.SurfaceIsland)
    border = com.intellij.util.ui.JBUI.Borders.empty(KitSpace.s4)
    fun line(c: javax.swing.JComponent) = add(javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, KitSwing.space(KitSpace.s1_5))).apply { isOpaque = false; add(c) })
    line(clicked); line(keyed); line(counting)
    for (view in views) add(view.apply {
      alignmentX = 0f
      border = javax.swing.BorderFactory.createCompoundBorder(
        javax.swing.BorderFactory.createLineBorder(KitSwing.color(KitColor.Border)), com.intellij.util.ui.JBUI.Borders.empty(KitSpace.s1, 0),
      )
    })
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

/**
 * `p15 agent-versions` (board `Updates`, frames 1, 2 and 4 to 9): fake `claude` under the dev home's
 * `.local/share/claude/versions/`, fake `codex` under its `lib/node_modules/@openai/codex/`, and fake `agy`, as the
 * programs of Settings › Agents. [j3.settings.AgentVersionsDev] gives the answers of each frame by address in place of
 * the network, and Claude's user and managed settings are files of the dev home. Each frame is drawn in J3 Light and
 * J3 Dark (`p15-versions-<frame>-<light|dark>.png`); the windows of an update that ended (frames 4 and 8) too. The line
 * says each row's words and buttons, and whether a real fetch ran: it must be 0. Fakes and files are
 * taken back at the end.
 */
internal suspend fun p15AgentVersions(project: Project): String {
  val home = J3Paths.home()
  val dev = j3.settings.AgentVersionsDev
  val dir = home.resolve("p15-versions-fakes")
  val claudeDir = home.resolve(".local/share/claude/versions/2.1.341")
  val codexDir = home.resolve("lib/node_modules/@openai/codex/bin")
  val userSettings = home.resolve(".claude/settings.json")
  val managed = home.resolve("p15-versions-managed")
  val latest = "https://downloads.claude.ai/claude-code-releases/latest"
  val stable = "https://downloads.claude.ai/claude-code-releases/stable"
  val codexNpm = "https://registry.npmjs.org/@openai/codex/latest"
  val fetchesBefore = dev.realFetches.get()
  // What the dev home's Claude settings held before: put back at the end.
  val userBefore = withContext(Dispatchers.IO) { if (Files.isRegularFile(userSettings)) Files.readAllBytes(userSettings) else null }
  val created = withContext(Dispatchers.IO) { listOf(userSettings.parent, home.resolve(".local"), home.resolve("lib")).filter { !Files.exists(it) } }
  suspend fun fakes(claudeBefore: String, claudeAfter: String) = withContext(Dispatchers.IO) {
    Files.createDirectories(dir); Files.createDirectories(claudeDir); Files.createDirectories(codexDir); Files.createDirectories(managed)
    mapOf(
      "claude" to fakeUpdateCli(claudeDir, "claude", claudeBefore, claudeAfter, exit = 0, slowS = 1),
      "codex" to fakeUpdateCli(codexDir, "codex", "0.177.1", "0.177.1", exit = 0, slowS = 1),
      "antigravity" to fakeUpdateCli(dir, "agy", "1.5.27", "1.5.27", exit = 0, slowS = 1),
    )
  }
  suspend fun settings(user: String?, managedText: String?) = withContext(Dispatchers.IO) {
    Files.createDirectories(userSettings.parent)
    if (user == null) Files.deleteIfExists(userSettings) else Files.writeString(userSettings, user)
    val file = managed.resolve("managed-settings.json")
    if (managedText == null) Files.deleteIfExists(file) else Files.writeString(file, managedText)
  }
  val statesService = AgentStatesService.getInstance()
  val versions = j3.settings.AgentVersionsService.getInstance()
  val updates = AgentUpdatesService.getInstance()
  val service = j3.settings.J3SettingsService.getInstance()
  val lookBefore = service.values.value.agentVersionLook
  val ids = listOf("claude", "codex", "antigravity")
  val said = ArrayList<String>()
  val pictures = ArrayList<String>()
  var dialog: j3.settings.J3SettingsDialog? = null
  // The fakes are the programs of these states alone, which the page shows in place of the app's.
  val states = statesService.forPage(listOf("claude" to claudeDir.resolve("claude"), "codex" to codexDir.resolve("codex"), "antigravity" to dir.resolve("agy"))
                                       .map { (id, path) -> AgentProgram(id, path.toString()) })
  fun row(id: String): String {
    val entry = j3.agents.AGENT_CATALOG.first { it.id == id }
    val cli = states.clis.value[id]
    val on = service.values.value.agentVersionLook
    val known = versions.versions.newest.value[id]?.takeIf { cli?.path != null && it.program == cli.path }
    val r = j3.settings.catalogPageRow(entry, AgentDefinitions.byId(id)?.name ?: entry.name, j3.settings.rowCheck(states.book.all.value[id], states.checks.value[id]), cli, emptySet(), home = System.getProperty("user.home"),
                                       offer = j3.settings.offerOf(cli, known, on), newest = known)
    val source = j3.settings.sourceLine(known, on, System.currentTimeMillis(), System.getProperty("user.home"))?.let { it.before + (it.place ?: "") + it.after }
    return "$id='${r.words}'${r.extraLine?.let { "+'$it'" } ?: ""} ${r.actions.map { it.label + (if (it.primary) "(blue)" else "") }}${source?.let { " src='$it'" } ?: ""}"
  }
  suspend fun again() {
    states.refresh(anew = true)
    versions.lookWhenChecked(states, ids, anew = true)
    delay(800)
    withTimeoutOrNull(40_000) { while (states.checks.value.values.any { it is AgentCheck.Checking }) delay(300) }
    delay(2_500)
  }
  suspend fun frame(name: String) {
    inBothThemes { theme ->
      val file = "p15-versions-$name-$theme.png"
      val d = dialog ?: return@inBothThemes
      again()
      if (theme == "light") said += "$name: " + ids.joinToString(" ; ") { row(it) }
      draw(d.rootPane, home.resolve(file))
      delay(500)
      pictures += draw(d.rootPane, home.resolve(file))
    }
  }
  suspend fun window(name: String, wanted: String?) {
    val cli = states.clis.value["claude"] ?: return
    val program = cli.path ?: return
    // Never a real program: only the fake of this command is updated.
    if (!Path.of(program).startsWith(claudeDir)) return run { said += "$name: not the fake, nothing was pressed" }
    val known = versions.versions.newest.value["claude"]?.takeIf { it.program == program }
    val facts = j3.agents.updateFacts("Claude Code", program, System.getProperty("user.home"), cli.version, known)
    withContext(Dispatchers.EDT) { updates.start(project, null, "claude", "Claude Code", program, cli.version, facts, wanted) { 0 } }
    withTimeoutOrNull(30_000) { while (updates.terminalOf("claude")?.result == null) delay(200) }
    delay(800)
    // The window is modal: the theme changes on the UI thread in any modality, or it would wait for the window.
    themesAnyModality { theme ->
      delay(500)
      updates.terminalOf("claude")?.window?.window?.let { pictures += draw(it, home.resolve("p15-versions-$name-$theme.png")) }
    }
    said += "$name: window='${updates.terminalOf("claude")?.result?.line}'"
    withContext(ANY_EDT) { updates.terminalOf("claude")?.window?.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
  }
  try {
    dev.home = home.toString()
    dev.managedDir = managed.toString()
    dev.answers = mapOf(latest to "2.1.345\n", stable to "2.1.341\n", codexNpm to """{"version":"0.177.1"}""")
    fakes("2.1.341", "2.1.345")
    settings(null, null)
    service.change { it.copy(agentVersionLook = true) }
    j3.settings.AgentsPageDev.states = states
    dialog = withContext(Dispatchers.EDT) { j3.settings.J3SettingsDialog(project, j3.settings.SettingsPage.AGENTS).also { it.window.pack() } }
    again()
    frame("1")
    // 2: the switch off.
    service.change { it.copy(agentVersionLook = false) }
    versions.versions.forget()
    delay(1_000)
    frame("2")
    service.change { it.copy(agentVersionLook = true) }
    // 5: the stable channel of a managed file, older and then newer than the installed version.
    settings(null, """{"autoUpdatesChannel":"stable"}""")
    fakes("2.1.345", "2.1.345")
    again()
    frame("5a")
    fakes("2.1.341", "2.1.345")
    dev.answers = dev.answers.orEmpty() + (stable to "2.1.345\n")
    again()
    frame("5b")
    // 6: updates turned off in the user's file; then the background updates alone.
    settings("""{"env":{"DISABLE_UPDATES":"1"}}""", null)
    again()
    frame("6a")
    settings("""{"env":{"DISABLE_AUTOUPDATER":"1"}}""", null)
    again()
    frame("6b")
    // 7: below the minimum.
    settings(null, """{"autoUpdatesChannel":"stable","minimumVersion":"2.1.340"}""")
    dev.answers = dev.answers.orEmpty() + (stable to "2.1.330\n")
    again()
    frame("7")
    // 9: the place did not answer.
    settings(null, null)
    dev.answers = dev.answers.orEmpty() + (latest to null)
    again()
    frame("9")
    // 4: an update that ends with the channel's version.
    dev.answers = dev.answers.orEmpty() + (latest to "2.1.345\n")
    again()
    window("4", "2.1.345")
    // 8: the command ends well, and the version stays behind.
    fakes("2.1.341", "2.1.341")
    again()
    window("8", "2.1.345")
    val fetches = dev.realFetches.get() - fetchesBefore
    return "realFetches=$fetches pictures=$pictures | " + said.joinToString(" | ")
  }
  finally {
    withContext(ANY_EDT) { updates.terminalOf("claude")?.window?.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) }
    dialog?.let { d -> withContext(Dispatchers.EDT) { d.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE) } }
    service.change { it.copy(agentVersionLook = lookBefore) }
    j3.settings.AgentsPageDev.states = null
    states.close()
    dev.answers = null
    dev.home = null
    dev.managedDir = null
    versions.versions.forget()
    withContext(Dispatchers.IO) {
      dir.toFile().deleteRecursively()
      managed.toFile().deleteRecursively()
      if (userBefore != null) Files.write(userSettings, userBefore) else Files.deleteIfExists(userSettings)
      Files.deleteIfExists(claudeDir.resolve("claude.version")); Files.deleteIfExists(claudeDir.resolve("claude"))
      Files.deleteIfExists(codexDir.resolve("codex.version")); Files.deleteIfExists(codexDir.resolve("codex"))
      for (folder in created) folder.toFile().deleteRecursively()
    }
  }
}

/** As [inBothThemes], in any modality: a modal window stays open meanwhile. */
private suspend fun themesAnyModality(draw: suspend (String) -> Unit) {
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(ANY_EDT) { laf.currentUIThemeLookAndFeel }
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(ANY_EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      delay(3500)
      draw(name)
    }
  }
  finally {
    withContext(kotlinx.coroutines.NonCancellable + ANY_EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
}
