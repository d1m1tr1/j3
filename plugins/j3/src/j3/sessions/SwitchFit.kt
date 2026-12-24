package j3.sessions

import j3.agents.AgentDefinition
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.J3Thread
import java.text.MessageFormat
import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3Switch") }

/** The text [key] of the bundle of the change of agent, with [parts]. An apostrophe is written twice in a text that has parts. */
internal fun switchWord(key: String, vararg parts: Any): String =
  if (parts.isEmpty()) words.getString(key) else MessageFormat.format(words.getString(key), *parts)

/** Whether an agent can take a thread over, and in which mode. */
internal sealed interface SwitchFit {
  /** It can. The thread is in [mode] then; [note] says so when that is another mode than now. */
  data class Fits(val mode: PermissionMode, val note: String? = null) : SwitchFit

  /** It cannot keep what the thread holds its agent to. [reason] is for the user. */
  data class Refused(val reason: String) : SwitchFit
}

/**
 * Whether the agent [to] can take [thread] over. Plan, Supervised and a read-only review are kept or the change is
 * refused; no mode becomes a looser one.
 *
 * [known] are the modes that a session of [to] reported last, for the command it has now; null when there was none.
 * They only decide what is offered: the modes of an agent that [AgentDefinition.learnsModes] are certain in its session
 * alone, and the start asks there again. So such an agent can be given a Supervised thread, and is given no review
 * unless it had an asking mode.
 */
internal fun switchFit(thread: J3Thread, to: AgentDefinition, known: Set<PermissionMode>?): SwitchFit {
  val mode = thread.permissionMode
  val own = if (to.learnsModes) known.orEmpty() else to.modeIds.keys
  val asks = PermissionMode.SUPERVISED in own
  return when {
    // Nobody has seen that it asks: it is given no review, whatever its session named.
    thread.isReview && to.askingUnproven -> SwitchFit.Refused(switchWord("fit.review", to.name))
    mode == PermissionMode.PLAN -> if (PermissionMode.PLAN in to.modes || (to.learnsModes && PermissionMode.PLAN in own)) SwitchFit.Fits(mode) else SwitchFit.Refused(switchWord("fit.plan", to.name))
    // A review has the modes Plan and Supervised, and its agent must hold itself to them: j3's answers alone do not.
    thread.isReview -> if (asks) SwitchFit.Fits(PermissionMode.SUPERVISED) else SwitchFit.Refused(switchWord("fit.review", to.name))
    mode != PermissionMode.SUPERVISED && mode in to.modes -> SwitchFit.Fits(mode)
    !asks && !to.learnsModes -> SwitchFit.Refused(switchWord("fit.asks", to.name))
    mode == PermissionMode.SUPERVISED -> SwitchFit.Fits(mode)
    else -> SwitchFit.Fits(PermissionMode.SUPERVISED, switchWord("fit.becomes", mode.label, PermissionMode.SUPERVISED.label, to.name))
  }
}
