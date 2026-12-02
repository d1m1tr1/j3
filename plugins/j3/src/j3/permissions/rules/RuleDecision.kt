package j3.permissions.rules

import j3.permissions.PermissionDecision
import j3.permissions.PermissionMode
import j3.permissions.PermissionRequest
import j3.permissions.decide
import j3.permissions.isPlanReview
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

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

/**
 * Whether a request names the file the rules are read from: by its name, in any folder and however it is cased, or by
 * a link that leads to the project's own. An agent must not loosen the rules it runs under.
 */
private fun namesRulesFile(request: PermissionRequest, projectPath: String): Boolean {
  if (request.paths.any { it.replace('\\', '/').trimEnd('/').substringAfterLast('/').equals(RULES_FILE, ignoreCase = true) }) return true
  try {
    val rules = Path.of(projectPath, RULES_FILE)
    val real = if (Files.exists(rules)) rules.toRealPath() else null
    for (path in request.paths) {
      val named = Path.of(path)
      if (!Files.exists(named)) continue
      val target = named.toRealPath()
      if (target.fileName?.toString().equals(RULES_FILE, ignoreCase = true) || (real != null && Files.isSameFile(target, real))) return true
    }
  }
  catch (_: InvalidPathException) {
    return true
  }
  catch (_: IOException) {
    // What cannot be looked at is not approved for the user.
    return true
  }
  return false
}

/**
 * Decides whether j3 answers a request itself, in this order: a plan review is the user's whatever a rule says; a
 * request that names `j3.json` is the user's; a `never` refuses; an `ask` asks; j3's allow rule approves with the
 * one-time choice, except in Plan, where the agent is to change nothing; then the permission mode ([decide]).
 * j3 never picks an answer that lasts ("always allow", "always reject").
 *
 * [projectPath] is the project whose `j3.json` holds the rules. The mode judges files against [workDir], the folder
 * the thread works in (a worktree, or the project itself), with the thread's own files [alsoFiles] as [decide] has them.
 */
fun decideWithRules(
  mode: PermissionMode, request: PermissionRequest, projectPath: String, verdict: RuleVerdict = RuleVerdict.None,
  alsoFiles: List<String> = emptyList(), workDir: String = projectPath,
): RuleDecision {
  if (isPlanReview(request.toolKind)) return RuleDecision.Ask
  if (namesRulesFile(request, projectPath) || (workDir != projectPath && namesRulesFile(request, workDir))) return RuleDecision.Ask
  return when (verdict) {
    is RuleVerdict.Never -> RuleDecision.Refuse(request.choices.firstOrNull { !it.allows && it.once }?.id, verdict.rule)
    is RuleVerdict.Ask -> RuleDecision.Ask
    is RuleVerdict.Allow -> {
      val approve = request.choices.firstOrNull { it.allows && it.once }
      if (mode == PermissionMode.PLAN || approve == null) RuleDecision.Ask else RuleDecision.Answer(approve.id)
    }
    RuleVerdict.None -> when (val byMode = decide(mode, request, workDir, alsoFiles)) {
      PermissionDecision.Ask -> RuleDecision.Ask
      is PermissionDecision.Answer -> RuleDecision.Answer(byMode.choiceId)
    }
  }
}
