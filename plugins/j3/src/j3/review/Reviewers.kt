package j3.review

import j3.agents.AgentDefinition
import j3.agents.ReadyState
import j3.agents.Readiness
import j3.permissions.PermissionMode
import j3.threads.AgentIdentity
import j3.threads.ReviewerPick
import java.text.MessageFormat
import java.util.ResourceBundle

/*
 * Who can review a thread (#93). One function answers for Details, the picker, the Review button, the card of a pull request and the tool
 * that asks for a review. Nothing else decides it, and nothing picks an agent by itself.
 */

private val reviewerWords by lazy { ResourceBundle.getBundle("messages.J3Reviewer") }

internal fun reviewerWord(key: String, vararg parts: Any): String =
  if (parts.isEmpty()) reviewerWords.getString(key) else MessageFormat.format(reviewerWords.getString(key), *parts)

/** Why an agent cannot review. */
enum class ReviewNo { REMOVED, CHANGED, NOT_INSTALLED, TOO_OLD, SIGNED_OUT, NO_ANSWER, NO_ACP, NOT_SEEN, NO_ASKING }

/** Whether an agent can review: [Can], as the program it is now, or [No], with the sentence for the user. */
sealed interface ReviewFit {
  data class Can(val agent: AgentDefinition, val identity: AgentIdentity) : ReviewFit
  data class No(val why: ReviewNo, val words: String) : ReviewFit
}

/** [agent] as it is picked now. */
fun reviewerPick(agent: AgentDefinition): ReviewerPick = ReviewerPick(j3.sessions.identityOf(agent), agent.name)

/**
 * Whether [agent] can be kept to reading: it has a mode that j3 knows as Plan or as asking first. [known] are the modes that its last session
 * named, for an agent that [AgentDefinition.learnsModes]; null, and so is the answer, when no session did. An agent of which nobody has seen
 * that it asks counts as one that does not.
 */
fun keepsToReading(agent: AgentDefinition, known: Set<PermissionMode>?): Boolean? = when {
  agent.askingUnproven -> false
  agent.learnsModes -> known?.let { PermissionMode.PLAN in it || PermissionMode.SUPERVISED in it }
  else -> PermissionMode.PLAN in agent.modeIds || PermissionMode.SUPERVISED in agent.modeIds
}

/** The mode a review by [reviewer] starts in: its Plan where it has one by definition, else the mode that asks first, else a Plan that its last session named ([known]). */
fun reviewMode(reviewer: AgentDefinition, known: Set<PermissionMode>?): PermissionMode = when {
  PermissionMode.PLAN in reviewer.modeIds -> PermissionMode.PLAN
  reviewer.learnsModes && known != null && PermissionMode.SUPERVISED !in known && PermissionMode.PLAN in known -> PermissionMode.PLAN
  else -> PermissionMode.SUPERVISED
}

/** What j3 answers when the agent of a thread asks for its reviewer (#92): the review [Ready] can start, or why none does. */
sealed interface AskReviewerCheck {
  /** The thread that asks is a review: it is not reviewed again, and starts nothing. */
  data object InReview : AskReviewerCheck

  /** The user has picked nobody for this thread. The agent cannot pick or change one. */
  data object NoReviewer : AskReviewerCheck

  /** The picked one cannot review: [words] say why, as the picker has it. */
  data class Cannot(val why: ReviewNo, val words: String) : AskReviewerCheck

  /** The review [threadId] of this thread is open: nothing new starts. */
  data class AlreadyOpen(val threadId: String) : AskReviewerCheck
  data class Ready(val agent: AgentDefinition, val identity: AgentIdentity) : AskReviewerCheck
}

/**
 * Whether a review of the thread [caller] can start because its own agent asks. [fit] is [whoCanReview] for its reviewer, null when that was not
 * looked at, and [open] its review that is open ([openReview]). Asked at the call and once more right before the start. It starts nothing.
 */
fun reviewerAskCheck(caller: j3.threads.J3Thread, fit: ReviewFit?, open: j3.threads.J3Thread?): AskReviewerCheck = when {
  caller.isReview -> AskReviewerCheck.InReview
  caller.reviewer == null -> AskReviewerCheck.NoReviewer
  fit is ReviewFit.No -> AskReviewerCheck.Cannot(fit.why, fit.words)
  open != null -> AskReviewerCheck.AlreadyOpen(open.id)
  fit is ReviewFit.Can -> AskReviewerCheck.Ready(fit.agent, fit.identity)
  // Nobody looked: that is no yes.
  else -> AskReviewerCheck.Cannot(ReviewNo.NO_ANSWER, reviewerWord("no.answer", caller.reviewer.name))
}

/**
 * Whether the agent of [pick] can review. [now] is the agent of that id as Settings have it, null when it is gone; [ready] what j3 knows of its
 * program and its sign-in; [known] as in [keepsToReading]. The first thing that is wrong is the reason. What was not checked yet is none: the
 * start finds out. It reads nothing and starts nothing.
 */
fun whoCanReview(pick: ReviewerPick, now: AgentDefinition?, ready: Readiness?, known: Set<PermissionMode>?): ReviewFit {
  val name = now?.name ?: pick.name
  fun no(why: ReviewNo, key: String, vararg more: Any) = ReviewFit.No(why, reviewerWord(key, name, *more))
  if (now == null) return no(ReviewNo.REMOVED, "no.gone")
  val identity = j3.sessions.identityOf(now)
  if (identity.copy(id = pick.agent.id) != pick.agent) return no(ReviewNo.CHANGED, "no.changed")
  when (ready?.state) {
    ReadyState.NOT_INSTALLED, ReadyState.LOCATED_GONE -> return no(ReviewNo.NOT_INSTALLED, "no.install")
    ReadyState.TOO_OLD -> {
      val version = ready.version
      val minimum = ready.minimum
      return if (version != null && minimum != null) no(ReviewNo.TOO_OLD, "no.old", version, minimum) else no(ReviewNo.TOO_OLD, "no.oldOnly")
    }
    null, ReadyState.NOT_CHECKED, ReadyState.CHECKED -> {}
  }
  ready?.check?.let { said ->
    if (said.found && said.detail == j3.agents.NO_ACP_MODE) return no(ReviewNo.NO_ACP, "no.acp")
    if (!said.found || j3.agents.handshakeFailed(said)) return no(ReviewNo.NO_ANSWER, "no.answer")
    if (said.signedIn == false) return no(ReviewNo.SIGNED_OUT, "no.signIn")
  }
  return when (keepsToReading(now, known)) {
    true -> ReviewFit.Can(now, identity)
    null -> no(ReviewNo.NOT_SEEN, "no.unseen")
    // Nobody has tried it is not the same as having no such mode.
    false -> no(ReviewNo.NO_ASKING, if (now.askingUnproven) "no.untested" else "no.asks")
  }
}

/** [whoCanReview] for [pick] at this moment, with what j3 knows of its program. [known] is asked for the modes of its last session: that reads a file. */
internal fun reviewerFit(pick: ReviewerPick, known: (AgentDefinition) -> Set<PermissionMode>?): ReviewFit {
  val now = j3.agents.AgentDefinitions.byId(pick.agent.id)
  return whoCanReview(pick, now, j3.settings.AgentStatesService.getInstance().book.all.value[j3.agents.gateId(pick.agent.id)], now?.let(known))
}
