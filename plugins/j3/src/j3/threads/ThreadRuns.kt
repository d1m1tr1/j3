package j3.threads

import kotlinx.serialization.Serializable

/**
 * One command that runs for the agent of a thread beside its turns: [command] in [folder]. Times are in epoch milliseconds.
 * It runs while [endedAt] is null. An end without an [exitCode] is one that nobody saw.
 */
@Serializable
data class RunRecord(
  val id: String, val command: String, val folder: String, val title: String,
  val startedAt: Long,
  val endedAt: Long? = null,
  val exitCode: Int? = null,
)

/** The commands of a thread that run beside its turns, or ran. */
val ThreadRuns: ThreadListFile<RunRecord> = ThreadListFile("runs.json", RunRecord.serializer())
