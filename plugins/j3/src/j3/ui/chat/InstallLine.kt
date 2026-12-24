package j3.ui.chat

import androidx.compose.runtime.Composable
import com.intellij.openapi.application.ApplicationManager
import j3.agents.versionWord
import j3.settings.AgentInstallsService
import j3.settings.InstallAction
import j3.settings.InstallOf
import j3.settings.InstallRun
import j3.settings.isOpen
import j3.settings.SignInTerminal
import j3.settings.openInstall
import j3.settings.runInstallAction
import j3.ui.kit.AgentBadge
import j3.ui.kit.BadgeSize
import j3.ui.kit.Kit
import j3.ui.kit.KitRing
import j3.ui.kit.RING_STEP
import j3.ui.kit.RingKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What stands before the words of a line: a ring that turns, the badge of the agent, or the amber dot. */
enum class InstallMark { RING, BADGE, WARN }

/** The line over the box of a thread about the install of its agent (board V15). [close]: the user can hide it. */
data class InstallLine(val agentId: String, val agentName: String, val mark: InstallMark, val text: String, val links: List<InstallAction>, val close: Boolean,
                       /** What `Update` in it is for. */
                       val update: j3.settings.UpdateOffer? = null)

/**
 * The line for [run]. [signedIn] is what the agent said of its sign-in, [signIn] whether j3 can open that, [canUpdate] whether
 * the program can update itself, [minimum] the lowest version that j3 takes.
 */
internal fun installLine(run: InstallRun, agentId: String, agentName: String, minimum: String?, signedIn: Boolean?, signIn: Boolean, canUpdate: Boolean): InstallLine {
  fun line(mark: InstallMark, text: String, vararg links: InstallAction?, close: Boolean = true) = InstallLine(agentId, agentName, mark, text, links.filterNotNull(), close)
  return when (run) {
    is InstallRun.Running -> line(InstallMark.RING, versionWord("gate.installing", agentName), InstallAction.OPEN_TERMINAL.takeIf { !run.terminalShown }, close = false)
    is InstallRun.Unseen -> line(InstallMark.WARN, versionWord("gate.installUnseen"), InstallAction.OPEN_TERMINAL.takeIf { !run.terminalShown }, InstallAction.HAS_ENDED, close = false)
    is InstallRun.NotThere -> when (run.exit) {
      0 -> line(InstallMark.WARN, versionWord("install.notFound", agentName), InstallAction.OPEN_TERMINAL, InstallAction.SETTINGS)
      else -> line(
        InstallMark.WARN, (run.exit?.let { versionWord("install.failed", "$it") } ?: versionWord("install.failedNoCode")) + " " + versionWord("line.terminalSays"),
        InstallAction.OPEN_TERMINAL, InstallAction.TRY_AGAIN,
      )
    }
    is InstallRun.Installed -> {
      val version = run.version
      if (run.tooOld && version != null) {
        return line(InstallMark.WARN, versionWord("install.tooOld", agentName, version, minimum.orEmpty()), if (canUpdate) InstallAction.UPDATE else InstallAction.HOW_TO_UPDATE, close = false)
      }
      val there = if (version == null) versionWord("install.installedNoVersion", agentName) else versionWord("install.installed", agentName, version)
      val asks = signIn && signedIn != true
      line(InstallMark.BADGE, there + " " + versionWord(if (asks) "line.signIn" else "line.send"), InstallAction.SIGN_IN.takeIf { asks })
    }
  }
}

/**
 * Which install a thread follows. It follows one of its agent that began, or moved on, while the thread's agent could not start for
 * want of its program, or while a message of the thread waits for it; no other thread says anything of an install.
 */
internal class FollowedInstall(known: InstallOf?) {
  private var known: Long? = known?.number
  private var follows: Long? = null
  private var agent: String? = null

  /** What of [install] the thread shows now; null for nothing. [needs]: its agent has no program to start. [running]: a message is on its way, or a turn runs. */
  @Synchronized
  fun shown(install: InstallOf?, needs: Boolean, running: Boolean, agentId: String): InstallOf? {
    if (agent != agentId) {
      // Another agent: what became of its installs before is nothing new.
      if (agent != null) known = install?.number
      follows = null
      agent = agentId
    }
    if (install == null) return null
    val new = install.number != known
    known = install.number
    if (install.number != follows) {
      if (!(needs && new) && !(install.run.isOpen && (needs || running))) return null
      follows = install.number
    }
    // The message goes: what became of the install is said no more.
    if (running && !install.run.isOpen) follows = null
    return install.takeIf { follows != null }
  }

  /** The × of the line. */
  @Synchronized
  fun hide() { follows = null }
}

/** The installs as a thread sees them. A test gives its own. */
class ThreadInstalls(
  runs: StateFlow<Map<String, InstallOf>>? = null,
  val act: (InstallAction, agentId: String, agentName: String, update: j3.settings.UpdateOffer?) -> Unit = { action, id, name, update -> runInstallAction(action, null, null, id, name, update) },
  val open: (agentId: String) -> Unit = { openInstall(null, null, it) },
  val signInOffered: (agentId: String) -> Boolean = SignInTerminal::offered,
) {
  val runs: StateFlow<Map<String, InstallOf>> by lazy {
    runs ?: if (ApplicationManager.getApplication() == null) MutableStateFlow(emptyMap()) else AgentInstallsService.getInstance().runs
  }
}

/** The line of an install over the box. */
@Composable
internal fun InstallStrip(line: InstallLine, onLink: (InstallAction, InstallLine) -> Unit, onHide: () -> Unit) {
  BoxStrip(
    mark = {
      when (line.mark) {
        InstallMark.RING -> KitRing(RingKind.Live, Kit.colors.inkMuted, RING_STEP, turning = true, identity = line.agentId)
        InstallMark.BADGE -> AgentBadge(line.agentId, line.agentName, size = BadgeSize.Inline)
        InstallMark.WARN -> StripWarnDot()
      }
    },
    text = line.text, links = line.links.map { StripLinkOf(it.label, tip = if (it == InstallAction.HAS_ENDED) versionWord("gate.hasEndedTip") else null) { onLink(it, line) } },
    onHide = onHide.takeIf { line.close },
  )
}
