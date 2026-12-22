package j3.threads

import java.util.concurrent.ConcurrentHashMap

/** Only a Replay thread named by a dev command or test may use Codex's forms, and an agent that a dev run or a test made. */
internal object CodexFormsDev {
  val replay: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** The ids of such agents. Their threads have the forms for as long as they have the agent. */
  val agents: MutableSet<String> = ConcurrentHashMap.newKeySet()
}

internal fun codexForms(agentId: String, threadId: String): Boolean =
  agentId == "codex" || (agentId == "replay" && threadId in CodexFormsDev.replay) || agentId in CodexFormsDev.agents

/** A child and a command can have the same id. Their tasks are separate in the thread. */
internal fun codexTaskId(kind: BackgroundKind, id: String, generation: Long = 0): String = when {
  kind == BackgroundKind.SUBAGENT -> "child:$id"
  generation == 0L -> "command:$id"
  else -> "command-$generation:$id"
}

private fun String.limitedTo(size: Int): String =
  if (length <= size) this else take(if (this[size - 1].isHighSurrogate()) size - 1 else size)

/** The reader can cut a name or an answer in the middle of a tool secret. */
private fun withoutCodexSecrets(text: String, secrets: Collection<String>): String {
  var cut = 0
  for (secret in secrets) {
    if (secret.length < 16) continue
    for (size in minOf(secret.length, text.length) downTo maxOf(8, cut + 1)) {
      if (text.regionMatches(text.length - size, secret, 0, size)) {
        cut = size
        break
      }
    }
  }
  val safe = if (cut == 0) text else text.dropLast(cut) + "[secret]"
  return j3.talk.withoutSecrets(safe, secrets)
}

/** The fields of a new background row. No raw input, output or file path goes with it. */
internal fun CodexStart.codexItem(toolKey: String, sessionId: String?, now: Long, secrets: Collection<String>): TranscriptItem.Background {
  val id = codexTaskId(task.kind, task.taskId, generation)
  val child = task.kind == BackgroundKind.SUBAGENT
  fun line(text: String, size: Int): String {
    val safe = withoutCodexSecrets(text, secrets)
    // A very long title may have a secret at the cut. Keep only whole words from its start.
    val head = if (safe.length <= 4_000) safe else safe.take(4_000).substringBeforeLast(' ', "")
    return j3.git.maskedLine(plainLine(head)).limitedTo(size)
  }
  return TranscriptItem.Background(
    key = "bg-codex-$id:$toolKey", taskId = id, toolKey = toolKey, command = line(words, if (child) 80 else 4_000),
    outputPath = "", startedAt = now, sessionId = sessionId, kind = task.kind.word, codex = true,
    model = task.model?.takeIf { child && it.length <= 100 && plainLine(it) == it }?.let { line(it, 100) },
  )
}

internal fun codexAnswer(text: String?, secrets: Collection<String>): String? {
  if (text == null || isLaunchReceipt(text)) return null
  return withoutCodexSecrets(text, secrets).limitedTo(100_000)
}
