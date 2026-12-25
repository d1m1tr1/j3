package j3.settings

import j3.agents.MakerCommand
import j3.agents.MakerWay
import j3.agents.NotOffered
import j3.agents.OutcomeTone
import j3.agents.versionWord

/*
 * What the window Install, the row in Settings and the line in a thread say of an install (board V11, V13 to V15). One
 * table for the three: [installEnd].
 */

/** What the user can do after an install. */
enum class InstallAction(val label: String) {
  SIGN_IN(versionWord("install.signIn")), TURN_ON(versionWord("install.turnOn")), UPDATE(j3.agents.UPDATE_LABEL), HOW_TO_UPDATE(j3.agents.RowControl.UPDATE.label),
  LOCATE(j3.agents.RowControl.LOCATE.label), HOW_TO_INSTALL(j3.agents.RowControl.INSTALL.label), TRY_AGAIN(j3.agents.RowControl.RETRY.label),
  OPEN_TERMINAL(AgentButton.OPEN_TERMINAL.label), HAS_ENDED(AgentButton.HAS_ENDED.label), SETTINGS(versionWord("strip.settings")),
}

/** Where an install stands, in words: the [line] in the colour of its [tone], what stands under it, and what can be done. */
data class InstallEnd(val line: String, val tone: OutcomeTone, val more: String, val actions: List<InstallAction>,
                      /** The program and the version that the words name: `Update` is for these. */
                      val update: UpdateOffer? = null)

/** What the command of [command] does, before it runs. */
fun whatItDoes(command: MakerCommand): String = when (command.way) {
  MakerWay.INSTALLER -> listOfNotNull(
    versionWord(if (command.system == j3.agents.MakerSystem.WINDOWS) "install.does.powershell" else "install.does.script", command.from),
    if (command.editsShell) versionWord("install.does.editsShell") else null, if (command.addsPath) versionWord("install.does.addsPath") else null,
  ).joinToString(" ")
  MakerWay.WINGET -> versionWord("install.does.winget")
  MakerWay.HOMEBREW -> versionWord("install.does.homebrew")
  MakerWay.NPM -> versionWord("install.does.npm")
}

/** Why the way of [command] is not offered for the agent [agentName]. */
fun notOfferedWords(command: MakerCommand, why: NotOffered, agentName: String): String {
  val way = command.way.label
  return when (why) {
    // The tool of a way has the way's own name, but for the installer.
    is NotOffered.Missing -> if (command.way == MakerWay.INSTALLER) versionWord("install.left.tool", way, why.tool) else versionWord("install.left.missing", way)
    is NotOffered.NodeTooOld -> if (why.has == null) versionWord("install.left.nodeUnread", way) else versionWord("install.left.node", way, "${why.has}", agentName, "${why.needs}")
    NotOffered.OtherSystem -> versionWord("install.left.system", way)
  }
}

/**
 * The words and the actions of [run] of the agent [agentName]; null while its command runs and j3 sees it. [minimum] is the
 * lowest version that j3 takes, [signIn] whether j3 can open the agent's sign-in, [canUpdate] whether the program can
 * update itself, and [on] whether the agent is on in the pickers now.
 */
fun installEnd(run: InstallRun, agentName: String, minimum: String?, home: String, signIn: Boolean, canUpdate: Boolean, on: Boolean): InstallEnd? = when (run) {
  is InstallRun.Running -> null
  is InstallRun.Unseen -> InstallEnd(versionWord("gate.installUnseen"), OutcomeTone.WARN, "", listOfNotNull(InstallAction.OPEN_TERMINAL.takeIf { !run.terminalShown }, InstallAction.HAS_ENDED))
  is InstallRun.NotThere -> when (run.exit) {
    0 -> InstallEnd(versionWord("install.notFound", agentName), OutcomeTone.WARN, versionWord("install.notFoundMore"), listOf(InstallAction.LOCATE, InstallAction.HOW_TO_INSTALL))
    else -> InstallEnd(
      if (run.exit == null) versionWord("install.failedNoCode") else versionWord("install.failed", "${run.exit}"), OutcomeTone.BAD, versionWord("install.failedMore"),
      listOf(InstallAction.TRY_AGAIN, InstallAction.HOW_TO_INSTALL),
    )
  }
  is InstallRun.Installed -> installedEnd(run, agentName, minimum, home, signIn, canUpdate, on)
}

private fun installedEnd(run: InstallRun.Installed, agentName: String, minimum: String?, home: String, signIn: Boolean, canUpdate: Boolean, on: Boolean): InstallEnd {
  val said = listOfNotNull(
    run.exit?.takeIf { it != 0 }?.let { versionWord("install.exitAllTheSame", "$it") },
    run.tookPlaceOf?.let { versionWord("install.tookPlace", shortPath(it, home)) },
  )
  val version = run.version
  if (run.tooOld && version != null) {
    return InstallEnd(
      versionWord("install.tooOld", agentName, version, minimum.orEmpty()), OutcomeTone.WARN, said.joinToString(" "),
      listOf(if (canUpdate) InstallAction.UPDATE else InstallAction.HOW_TO_UPDATE),
    )
  }
  val line = when {
    run.ran -> if (version == null) versionWord("install.installedNoVersion", agentName) else versionWord("install.installed", agentName, version)
    else -> if (version == null) versionWord("install.thereNoVersion", agentName) else versionWord("install.there", agentName, version)
  }
  val pickers = if (on) versionWord("install.on") + " " + versionWord(if (signIn) "install.next" else "install.asksLater") else versionWord("install.off")
  return InstallEnd(line, OutcomeTone.GOOD, (said + pickers).joinToString(" "), listOfNotNull(InstallAction.TURN_ON.takeIf { !on }, InstallAction.SIGN_IN.takeIf { signIn }))
}
