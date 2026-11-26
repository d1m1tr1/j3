package j3.permissions

import j3.agents.PermissionChoice
import java.nio.file.Path

/** What the agent wants to do: the kind of tool, the files it names, and the answers it offers. */
data class PermissionRequest(val toolKind: String, val paths: List<String>, val choices: List<PermissionChoice>)

sealed interface PermissionDecision {
  /** Show the request to the user. */
  data object Ask : PermissionDecision

  /** Answer for the user with this choice. */
  data class Answer(val choiceId: String) : PermissionDecision
}

private val EDIT_KINDS = setOf("edit", "delete", "move")

/**
 * Decides whether j3 answers a request itself.
 *
 * j3 only ever approves, and only with a one-time choice: it never rejects on the user's behalf and never picks an
 * "always allow" answer, which would change the agent's behaviour beyond this one request. Whenever something cannot be
 * shown to be covered by the mode, the answer is to ask.
 */
fun decide(mode: PermissionMode, request: PermissionRequest, projectPath: String): PermissionDecision {
  val approve = request.choices.firstOrNull { it.allows && it.once }?.let { PermissionDecision.Answer(it.id) } ?: return PermissionDecision.Ask
  return when (mode) {
    PermissionMode.SUPERVISED -> PermissionDecision.Ask
    // In Auto the agent reviews its own actions; a request that still reaches j3 is one it wants a person to see.
    PermissionMode.AUTO -> PermissionDecision.Ask
    PermissionMode.FULL_ACCESS -> approve
    PermissionMode.AUTO_ACCEPT_EDITS ->
      if (request.toolKind in EDIT_KINDS && request.paths.isNotEmpty() && request.paths.all { isInside(it, projectPath) }) approve
      else PermissionDecision.Ask
  }
}

/** True when [path] is a file somewhere under [folder]. Works on the text of the paths only; nothing on disk is touched. */
private fun isInside(path: String, folder: String): Boolean {
  val root = Path.of(folder).toAbsolutePath().normalize()
  val target = root.resolve(path).normalize()
  return target != root && target.startsWith(root)
}
