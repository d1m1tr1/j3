package j3.permissions.rules

import j3.permissions.PermissionDecision
import j3.permissions.PermissionMode
import j3.permissions.PermissionRequest
import j3.permissions.decide
import j3.permissions.isPlanReview

/** What j3 does with a request once the rules have spoken. */
sealed interface RuleDecision {
  /** Show the request to the user. */
  data object Ask : RuleDecision

  /** Answer for the user with this choice. */
  data class Answer(val choiceId: String) : RuleDecision

  /**
   * Refused by the project's rule [rule], which is the user's own word given beforehand: answered with the agent's
   * one-time refusing choice [choiceId]; with none offered (null) the request is ended as one nobody answered.
   */
  data class Refuse(val choiceId: String?, val rule: String) : RuleDecision
}

private const val RULES_FILE = "j3.json"

/** Whether a request names the file the rules are read from, in any folder and however its name is cased: an agent must not loosen the rules it runs under. */
private fun namesRulesFile(request: PermissionRequest): Boolean =
  request.paths.any { it.replace('\\', '/').trimEnd('/').substringAfterLast('/').equals(RULES_FILE, ignoreCase = true) }

/**
 * Decides whether j3 answers a request itself, in this order: a plan review is the user's whatever a rule says; a
 * request that names `j3.json` is the user's; a `never` refuses; an `ask` asks; j3's allow rule approves with the
 * one-time choice, except in Plan, where the agent is to change nothing; then the permission mode ([decide]).
 * j3 never picks an answer that lasts ("always allow", "always reject").
 */
fun decideWithRules(mode: PermissionMode, request: PermissionRequest, projectPath: String, verdict: RuleVerdict = RuleVerdict.None): RuleDecision {
  if (isPlanReview(request.toolKind)) return RuleDecision.Ask
  if (namesRulesFile(request)) return RuleDecision.Ask
  return when (verdict) {
    is RuleVerdict.Never -> RuleDecision.Refuse(request.choices.firstOrNull { !it.allows && it.once }?.id, verdict.rule)
    is RuleVerdict.Ask -> RuleDecision.Ask
    is RuleVerdict.Allow -> {
      val approve = request.choices.firstOrNull { it.allows && it.once }
      if (mode == PermissionMode.PLAN || approve == null) RuleDecision.Ask else RuleDecision.Answer(approve.id)
    }
    RuleVerdict.None -> when (val byMode = decide(mode, request, projectPath)) {
      PermissionDecision.Ask -> RuleDecision.Ask
      is PermissionDecision.Answer -> RuleDecision.Answer(byMode.choiceId)
    }
  }
}
