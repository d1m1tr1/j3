package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.intellij.openapi.application.EDT
import j3.J3Paths
import j3.agents.AGENT_CATALOG
import j3.agents.AgentState
import j3.agents.Changing
import j3.agents.Channel
import j3.agents.GateHeld
import j3.agents.ProgramChange
import j3.agents.UpdatePhase
import j3.sessions.RefusedModel
import j3.settings.UpdateEnd
import j3.settings.VersionNotice
import j3.ui.chat.VersionLineFacts
import j3.ui.chat.VersionStrip
import j3.ui.chat.versionLine
import j3.ui.details.Comes
import j3.ui.details.WhenItComes
import j3.agents.Found
import j3.agents.Install
import j3.agents.InstallWay
import j3.agents.Machine
import j3.agents.NotKnownWhy
import j3.agents.Offer
import j3.agents.ProgramFound
import j3.agents.placeOf
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveProvider
import j3.sessions.Owner
import j3.sessions.RanVersion
import j3.settings.AgentsPageRow
import j3.settings.Newest
import j3.settings.UpdateRun
import j3.settings.sourceLine
import j3.ui.chat.UpdatePress
import j3.ui.details.DetailsFacts
import j3.ui.details.DetailsView
import j3.ui.details.FactRow
import j3.ui.details.VersionFacts
import j3.ui.details.versionRow
import j3.agents.FileMark
import j3.agents.InstalledProgram
import j3.agents.MAKER_COMMANDS
import j3.agents.ToolsHere
import j3.agents.makerLine
import j3.agents.makerPlans
import j3.agents.minimumOf
import j3.agents.waysFor
import j3.permissions.PermissionMode
import j3.settings.AgentCheck
import j3.settings.AgentTab
import j3.settings.AgentsPageActions
import j3.settings.AgentsPageContent
import j3.settings.CliInfo
import j3.settings.INSTALL_WIDTH
import j3.settings.InstallBody
import j3.settings.InstallOf
import j3.settings.InstallRun
import j3.settings.InstallShown
import j3.settings.InstallWindowActions
import j3.settings.PickerSwitch
import j3.settings.UpdateOffer
import j3.settings.catalogPageRow
import j3.settings.installEnd
import j3.ui.chat.ChatState
import j3.ui.chat.ComposerModelButton
import j3.ui.chat.InstallStrip
import j3.ui.chat.NewThreadChoices
import j3.ui.chat.PickerSections
import j3.ui.chat.SwitchLine
import j3.ui.chat.SwitchLink
import j3.ui.chat.SwitchStrip
import j3.ui.chat.installLine
import j3.ui.chat.noAgentLine
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import j3.settings.AgentDot
import j3.welcome.WelcomeAction
import j3.welcome.WelcomeActions
import j3.settings.WelcomeAgentRow
import j3.welcome.WelcomeAgents
import j3.welcome.WelcomeCard
import j3.welcome.WelcomeInstalled
import j3.welcome.WelcomeOther
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.imageio.ImageIO

private class VersionShot(val name: String, val width: Int, val content: @Composable () -> Unit)

private fun fakeProgram(id: String) = "/usr/local/bin/$id".let { InstalledProgram(id, it, it, FileMark(it, 1, 1), located = false, script = false) }

private fun welcomeShots(): List<VersionShot> {
  val nothing = WelcomeActions(use = {}, signIn = {}, addAgent = {}, install = {}, addProject = {}, startWithoutProject = {})
  val claude = WelcomeInstalled(WelcomeAgentRow("claude", "Claude Code", AgentDot.READY, "Found · 2.1.357 · sign-in not checked"), listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), PickerSwitch(true, true), used = true)
  val opencode = WelcomeInstalled(WelcomeAgentRow("opencode", "OpenCode", AgentDot.ATTENTION, "Found · 2.6.7 · not signed in"), listOf(WelcomeAction.SIGN_IN, WelcomeAction.USE), PickerSwitch(true, true), used = false)
  val codex = WelcomeInstalled(WelcomeAgentRow("codex", "Codex", AgentDot.ATTENTION, "Too old: 0.160.0, needs 0.166.0"), listOf(WelcomeAction.RUN_UPDATE), PickerSwitch(false, false, "Update Codex first."), used = false,
                               update = UpdateOffer("codex", "Codex", fakeProgram("codex"), "0.160.0"))
  fun others(vararg ids: Pair<String, String>, installs: (String) -> Boolean = { true }) = ids.map { (id, name) -> WelcomeOther(id, name, makerLine(id).orEmpty(), installs(id), makerPlans(id)) }
  val some = WelcomeAgents(listOf(claude, opencode, codex), others("antigravity" to "Antigravity", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI"))
  val all = arrayOf("antigravity" to "Antigravity", "claude" to "Claude Code", "codex" to "Codex", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI", "opencode" to "OpenCode")
  val none = WelcomeAgents(emptyList(), others(*all))
  // E6 of board `2026-12-25-easy-start-screens` (#115): the same on Windows.
  val windows = WelcomeAgents(emptyList(), others(*all) { j3.agents.canInstallHere(it, "windows") })
  val looking = WelcomeAgents(listOf("claude" to "Claude Code", "codex" to "Codex").map { (id, name) ->
    WelcomeInstalled(WelcomeAgentRow(id, name, AgentDot.OFF, "Checking…"), emptyList(), switch = null, used = false)
  }, emptyList(), looking = true, more = 4)
  return listOf(Triple("some", 592, some), Triple("some", 360, some), Triple("none", 592, none), Triple("e6", 592, windows), Triple("e6", 360, windows), Triple("looking", 592, looking)).map { (name, width, agents) ->
    VersionShot("v10-$name", width) { WelcomeCard(agents, null, nothing) }
  }
}

private fun settingsShots(): List<VersionShot> {
  fun row(id: String, version: String?, signedIn: Boolean? = null, hidden: Set<String> = emptySet(), install: InstallRun? = null): j3.settings.AgentsPageRow {
    val entry = AGENT_CATALOG.first { it.id == id }
    val cli = if (version == null) CliInfo(null, null, false) else CliInfo(fakeProgram(id).path, version, false, updates = true, program = fakeProgram(id))
    return catalogPageRow(entry, if (id == "claude") "Claude Code" else entry.name, AgentCheck.Known(AgentState(version != null, null, signedIn, "")), cli, hidden, installs = true, install = install)
  }
  val rows = listOf(
    row("claude", "2.1.357", true), row("codex", "0.160.0"), row("opencode", "2.6.7", false), row("gemini", "0.74.1", hidden = setOf("gemini")),
    row("cursor", null), row("copilot", null), row("grok", null), row("antigravity", null, install = InstallRun.Running(terminalShown = false)),
  )
  val nothing = AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {})
  return listOf(
    VersionShot("v11-page", 620) { AgentsPageContent(rows, 0, nothing, look = true) },
    VersionShot("v4-switch", 620) { AgentsPageContent(rows, 0, nothing, look = true, j3Look = true, tab = AgentTab.UPDATES) },
  )
}

/** The rows of V4, V6 and V7. */
private fun rowShots(): List<VersionShot> {
  val now = System.currentTimeMillis()
  val home = System.getProperty("user.home")
  val machine = Machine("darwin", "arm64")
  fun newest(id: String, install: Install, version: String, channel: Channel? = null) =
    Newest(placeOf(id, install, channel, version, machine), install, version, false, now - 120_000, null, fakeProgram(id).path)
  fun row(id: String, version: String?, offer: Offer?, newest: Newest? = null, signedIn: Boolean? = null, updates: Boolean = true, update: UpdateRun? = null, off: Boolean = false): AgentsPageRow {
    val entry = AGENT_CATALOG.first { it.id == id }
    val cli = if (version == null) CliInfo(null, null, false) else CliInfo(fakeProgram(id).path, version, false, updates, program = fakeProgram(id), updatesOff = Found.File("$home/.claude/settings.json").takeIf { off })
    return catalogPageRow(entry, if (id == "claude") "Claude Code" else entry.name, AgentCheck.Known(AgentState(version != null, null, signedIn, "")), cli, emptySet(), update = update, home = home, offer = offer, newest = newest)
      .let { it.copy(source = sourceLine(newest, true, now, home).takeIf { update == null }) }
  }
  val claude = newest("claude", Install(InstallWay.CLAUDE_INSTALLER), "2.1.357", Channel.LATEST)
  val npm = newest("codex", Install(InstallWay.NPM, "@openai/codex"), "0.180.0")
  val v4 = listOf(
    row("claude", "2.1.352", Offer.Newer("2.1.357"), claude, true), row("codex", "0.180.0", Offer.Newest, npm, true),
    row("antigravity", "1.5.32", Offer.Newer("1.6.3"), newest("antigravity", Install(InstallWay.VENDOR), "1.6.3")), row("opencode", null, null),
  )
  val runs = listOf(
    row("claude", "2.1.352", Offer.Newer("2.1.357"), null, true, update = UpdateRun.Running(terminalShown = false)),
    row("codex", "0.179.0", Offer.Newer("0.180.0"), null, true, update = UpdateRun.Running(terminalShown = false, unseen = true)),
    row("antigravity", "1.5.32", Offer.Newer("1.6.3"), null, update = UpdateRun.Ended("1.5.32", 1)),
  )
  val v6 = listOf(row("claude", "2.1.290", null, null, true), row("claude", "2.1.290", Offer.TurnedOff, null, true, off = true))
  val v7 = listOf(
    row("gemini", "0.60.0", Offer.Newer("0.74.1"), newest("gemini", Install(InstallWay.NPM, "@google/gemini-cli"), "0.74.1"), updates = false),
    row("codex", "0.179.0", Offer.NotKnown(NotKnownWhy.NO_PLACE), Newest(null, null, null, false, null, null, fakeProgram("codex").path), true),
  )
  val nothing = AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {})
  return listOf("v4-rows" to v4, "v4-runs" to runs, "v6-rows" to v6, "v7-rows" to v7).flatMap { (name, rows) ->
    (if (name == "v4-rows") listOf(672, 420) else listOf(672)).map { width -> VersionShot(name, width) { AgentsPageContent(rows, 0, nothing, look = true) } }
  }
}

/** The frames A1 to A3 of board `2026-12-25-adapters` (#111) and E1 to E3 of `2026-12-25-easy-start-screens` (#112), from the views of the app. */
private fun adapterShots(): List<VersionShot> {
  val now = System.currentTimeMillis()
  val home = System.getProperty("user.home")
  val machine = Machine("darwin", "arm64")
  fun row(id: String, version: String, signedIn: Boolean?, install: Install?, state: j3.agents.AdapterState?): AgentsPageRow {
    val entry = AGENT_CATALOG.first { it.id == id }
    val newest = install?.let { Newest(placeOf(id, it, if (id == "claude") Channel.LATEST else null, version, machine), it, version, false, now - 120_000, null, fakeProgram(id).path) }
    val cli = CliInfo(fakeProgram(id).path, version, false, updates = true, program = fakeProgram(id))
    return catalogPageRow(entry, if (id == "claude") "Claude Code" else entry.name, AgentCheck.Known(AgentState(true, null, signedIn, "")), cli, emptySet(), home = home, offer = Offer.Newest, newest = newest)
      .copy(source = sourceLine(newest, true, now, home), adapter = state?.let { s -> j3.agents.adapterVersion(id)?.let { j3.settings.adapterLine(it, s) } })
  }
  fun claude(state: j3.agents.AdapterState) = row("claude", "2.1.358", true, Install(InstallWay.CLAUDE_INSTALLER), state)
  fun codex(state: j3.agents.AdapterState) = row("codex", "0.180.0", true, Install(InstallWay.NPM, "@openai/codex"), state)
  val nothing = AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {})
  val frames = listOf(
    "a1" to listOf(claude(j3.agents.AdapterState.Ready()), codex(j3.agents.AdapterState.PartOfJ3()), row("antigravity", "1.6.4", null, null, null)),
    "a2" to listOf(
      claude(j3.agents.AdapterState.Downloading(84_000_000, 226_000_000)), claude(j3.agents.AdapterState.Downloading(0, null)), claude(j3.agents.AdapterState.Failed("Could not download the Claude Code adapter.")),
    ),
    "a2-more" to listOf(
      codex(j3.agents.AdapterState.NeedsNode(j3.agents.NodeHere.Missing, 20)), codex(j3.agents.AdapterState.NeedsNode(j3.agents.NodeHere.TooOld(18), 20)), claude(j3.agents.AdapterState.Later),
    ),
    "e1" to listOf(false, true).flatMap { own ->
      val node = j3.agents.NodeHere.Good("node", if (own) j3.agents.NODE_VERSION else "26.8.2", own = own)
      listOf(claude(j3.agents.AdapterState.Ready(node)), codex(j3.agents.AdapterState.PartOfJ3(node)))
    },
    "e2" to listOf(
      claude(j3.agents.AdapterState.GettingNode(12_000_000, 53_000_000, first = true)), codex(j3.agents.AdapterState.GettingNode(12_000_000, 53_000_000, first = false)),
      codex(j3.agents.AdapterState.NodeFailed("", j3.agents.NodeTrouble.DOWNLOAD)), codex(j3.agents.AdapterState.NodeFailed("", j3.agents.NodeTrouble.CHECK)),
    ),
    "e2-more" to listOf(
      claude(j3.agents.AdapterState.Ready()), codex(j3.agents.AdapterState.NeedsNode(j3.agents.NodeHere.Missing, 20)), codex(j3.agents.AdapterState.NodeLater),
    ),
  )
  return frames.map { (name, rows) ->
    VersionShot(name, 672) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s3)) {
        // Two rows of one agent cannot stand in one list.
        if (name == "a1") AgentsPageContent(rows, 0, nothing, look = true) else for (row in rows) AgentsPageContent(listOf(row), 0, nothing, look = true)
      }
    }
  } + VersionShot("a3", 672) { AgentsPageContent(emptyList(), 0, nothing, look = true, adapters = true, suggest = true, j3Look = true, tab = AgentTab.UPDATES) }
}

/** The row Version of Details, V1 and V3. */
private fun detailsShots(): List<VersionShot> {
  fun facts(version: String, installed: String, newer: String? = null, updates: Boolean = true, live: List<String> = emptyList(), press: UpdatePress = UpdatePress("Runs: claude update", true)) = VersionFacts(
    "claude", "Claude Code", RanVersion("claude", version, true), true, live.map { LiveEntry(it, it, LiveKind.COMMAND, LiveProvider.CLAUDE, Owner(1, "s"), it, it, 0) },
    readyForShots("claude", signedIn = true).copy(version = installed, found = ProgramFound.There(fakeProgram("claude")), minimum = null, updates = updates), newer?.let { Offer.Newer(it) }, press,
  )
  val states = listOf(
    "v1-details" to facts("2.1.352", "2.1.352", "2.1.357"), "v1-details-dim" to facts("2.1.352", "2.1.352", "2.1.357", press = UpdatePress("", false)), "v7-details" to facts("0.60.0", "0.60.0", "0.74.1", updates = false),
    "v3-details-next" to facts("2.1.352", "2.1.357"), "v3-details-command" to facts("2.1.352", "2.1.357", live = listOf("npm run dev")),
  )
  return states.map { (name, facts) ->
    val thread = listOfNotNull(FactRow("Agent", "Claude Code"), versionRow(facts), FactRow("Model", "Opus 5.5 · Medium"), FactRow("Mode", "Supervised", "· Normal"))
    VersionShot(name, 328) { Box(Modifier.height(S.s6 * 8)) { DetailsView(DetailsFacts(title = "Round the cart totals", threadId = "t1", thread = thread, started = true), emptySet()) } }
  }
}

private fun pickerShots(): List<VersionShot> {
  val names = listOf("claude" to "Claude Code", "opencode" to "OpenCode", "gemini" to "Gemini CLI", "copilot" to "GitHub Copilot CLI", "antigravity" to "Antigravity")
  val missing = names.associate { (id, _) -> id to j3.agents.Readiness(id, j3.agents.ProgramFound.Missing, null, null, AgentState(false, null, null, "")) }
  fun state(noAgent: Boolean) = ChatState(
    title = "New thread", items = emptyList(), blocks = emptyList(), running = false, canSend = true, models = emptyList(), modelId = null, agentName = "Claude Code", agentNames = names.map { it.second },
    permissionMode = PermissionMode.SUPERVISED, permissionModes = listOf(PermissionMode.SUPERVISED), efforts = emptyList(), effortId = null, noAgent = noAgent,
    newThread = NewThreadChoices(emptyList(), null, canWorktree = false, worktree = false, baseBranches = emptyList(), baseBranch = null, agents = names, agentId = "claude", locked = false),
  )
  return listOf(false, true).map { none ->
    val ready = if (none) missing else missing + listOf("claude", "opencode").associateWith { readyForShots(it, signedIn = true) }
    VersionShot(if (none) "v12-none" else "v12-two", 340) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s3)) {
        PickerSections(state(none), ready, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = {})
        if (none) {
          SwitchStrip(noAgentLine(), canTry = false) {}
          ComposerModelButton(state(true), "Agent and model") {}
        }
      }
    }
  }
}

private fun windowShots(): List<VersionShot> {
  val nothing = InstallWindowActions(pick = {}, run = {}, look = {}, close = {}, act = { _, _ -> }, browse = {})
  val tools = ToolsHere("mac", curl = true, shells = setOf("bash", "sh"), brew = true, npm = true, node = 24)
  val left = tools.copy(npm = false, node = null)
  val windows = ToolsHere("windows", curl = true, shells = emptySet(), brew = false, npm = true, node = 24, powershell = true, winget = true)
  fun choose(id: String, with: ToolsHere = tools, at: Int = 0) = InstallShown.Choose(waysFor(id, with), at)
  fun ran(run: InstallRun) = InstallShown.Ran(InstallOf(1, run, MAKER_COMMANDS.getValue("claude").first()))
  fun there(id: String, at: Int, run: InstallRun) = InstallShown.Ran(InstallOf(1, run, waysFor(id, windows).offered[at]))
  val states = listOf(
    Triple("v13-ways", "Claude Code", choose("claude")), Triple("v13-another", "Claude Code", choose("claude", at = 1)), Triple("v13-missing", "Codex", choose("codex", left)),
    Triple("v13-notool", "Gemini CLI", InstallShown.NoTools(waysFor("gemini", left.copy(brew = false)).left)),
    Triple("v14-runs", "Claude Code", ran(InstallRun.Running(true))), Triple("v14-installed", "Claude Code", ran(InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = 0))),
    Triple("v14-failed", "Claude Code", ran(InstallRun.NotThere(1))), Triple("v14-notfound", "Claude Code", ran(InstallRun.NotThere(0))),
    // E4 and E5 of board `2026-12-25-easy-start-screens` (#113): Windows.
    Triple("e4-claude", "Claude Code", choose("claude", windows)), Triple("e4-winget", "Claude Code", choose("claude", windows, at = 1)),
    Triple("e4-codex", "Codex", choose("codex", windows.copy(npm = false, node = null))), Triple("e4-antigravity", "Antigravity", choose("antigravity", windows)),
    Triple("e5-runs", "Claude Code", there("claude", 1, InstallRun.Running(true))), Triple("e5-installed", "Claude Code", there("claude", 1, InstallRun.Installed("2.1.356", tooOld = false, on = true, exit = 0))),
    Triple("e5-failed", "Antigravity", there("antigravity", 0, InstallRun.NotThere(1))),
  )
  return states.map { (file, name, shown) ->
    val end = (shown as? InstallShown.Ran)?.let { installEnd(it.install.run, name, minimumOf("claude"), "/Users/me", signIn = true, canUpdate = true, on = true) }
    VersionShot(file, INSTALL_WIDTH) {
      InstallBody(name, shown, end, nothing, if (shown is InstallShown.Ran) ({ Box(Modifier.fillMaxWidth().height(S.s6 * 2).background(Kit.colors.surfaceFrame)) }) else null)
    }
  }
}

private fun lineShots(): List<VersionShot> {
  fun line(run: InstallRun, signedIn: Boolean? = null) = installLine(run, "claude", "Claude Code", minimumOf("claude"), signedIn, signIn = true, canUpdate = true)
  val installed = InstallRun.Installed("2.1.357", tooOld = false, on = true, exit = 0)
  val lines = listOf(
    line(InstallRun.Running(terminalShown = false)), line(installed), line(installed, signedIn = true), line(InstallRun.NotThere(0)), line(InstallRun.NotThere(1)),
    line(InstallRun.Installed("2.1.290", tooOld = true, on = true, exit = 0)), line(InstallRun.Unseen(false)),
  )
  val gone = SwitchLine("claude", "Claude Code", true, "Claude Code was not found on this computer. Your message is back in the box.", listOf(SwitchLink.INSTALL, SwitchLink.SETTINGS))
  return listOf(720, 320).map { width ->
    VersionShot("v15-lines", width) {
      Column(verticalArrangement = Arrangement.spacedBy(S.s2)) {
        SwitchStrip(gone, canTry = false) {}
        for (each in lines) InstallStrip(each, onLink = { _, _ -> }, onHide = {})
      }
    }
  }
}

/** The lines over the box, V1, V2, V3, V7 and V8. */
private fun versionLineShots(): List<VersionShot> {
  fun ready(id: String, version: String, updates: Boolean = true) = readyForShots(id, signedIn = true).copy(version = version, found = ProgramFound.There(fakeProgram(id)), minimum = null, updates = updates)
  val notice = VersionNotice("claude", "2.1.357", "2.1.352", "t", stable = false)
  val out = VersionLineFacts("claude", "Claude Code", "t", notice, ready = ready("claude", "2.1.352"))
  fun end(kind: UpdateEnd.Kind, after: String? = null, exit: Int? = 0) =
    out.copy(notice = null, end = UpdateEnd("claude", "2.1.352", "2.1.357", kind, after, exit, fakeProgram("claude")), run = UpdateRun.Running(terminalShown = false).takeIf { kind == UpdateEnd.Kind.RUNS })
  val changed = end(UpdateEnd.Kind.CHANGED, "2.1.357")
  val scenes = listOf(
    "v1-lines" to listOf(out, out.copy(notice = notice.copy(stable = true))),
    "v2-lines" to listOf(out.copy(held = GateHeld(1)), out.copy(held = GateHeld(2))),
    "v3-lines" to listOf(
      end(UpdateEnd.Kind.RUNS), changed, changed.copy(comes = WhenItComes(Comes.COMMAND, "npm run dev")), end(UpdateEnd.Kind.FAILED, exit = 1), end(UpdateEnd.Kind.SAME, "2.1.352"), end(UpdateEnd.Kind.NOT_READ),
      end(UpdateEnd.Kind.RUNS).copy(changing = Changing(ProgramChange.UPDATE, UpdatePhase.UNSEEN)),
    ),
    "v7-lines" to listOf(VersionLineFacts("gemini", "Gemini CLI", "t", VersionNotice("gemini", "0.74.1", "0.60.0", "t", false), ready = ready("gemini", "0.60.0", updates = false))),
    "v8-lines" to listOf(out.copy(refusedModel = RefusedModel("claude", "claude-opus-5-6", "Opus 5.5"))),
  )
  return scenes.flatMap { (name, facts) ->
    listOf(720, 320).map { width ->
      VersionShot(name, width) { Column(verticalArrangement = Arrangement.spacedBy(S.s2)) { for (each in facts) versionLine(each)?.let { VersionStrip(it, { _, _ -> }) {} } } }
    }
  }
}

/**
 * `versions-shots` (#90): the lines over the box of V1, V2, V3, V7 and V8, the frames V10 to V15, the rows of V4, V6 and V7 and those of Details in V1 and V3 of board `AgentVersions` from made-up states, drawn off screen in j3 Light and
 * j3 Dark (`dev-frame-versions-<v>-<variant>-<width>-<light|dark>.png`). No agent is looked for, and nothing is run.
 */
internal suspend fun versionsShots(): String {
  val shots = welcomeShots() + settingsShots() + rowShots() + adapterShots() + detailsShots() + pickerShots() + windowShots() + lineShots() + versionLineShots()
  val sizes = ArrayList<String>()
  inBothThemes { theme ->
    for (shot in shots) {
      val image = withContext(Dispatchers.EDT) {
        StatesSheet.compose(shot.width, 1_200) { Box(Modifier.fillMaxWidth().background(Kit.colors.surfaceFrame).padding(S.s3)) { shot.content() } }
      }
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-versions-${shot.name}-${shot.width}-$theme.png").toFile()) }
      sizes += "${shot.name}-${shot.width}-$theme=${image.width}x${image.height}"
    }
  }
  return "pictures=${sizes.size} $sizes"
}
