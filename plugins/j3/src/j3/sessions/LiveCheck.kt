package j3.sessions

/** One read of Claude's record that was asked for: whether it read, and the number of successful reads by then. */
data class ReadOutcome(val ok: Boolean, val reads: Long)

/** How often the liveness check looks at the processes of live commands, in milliseconds (#79 Call 6). */
const val LIVE_CHECK_MS = 5_000L

/**
 * The liveness check of a session (#79 Ruling 3, Call 6). One round ([once]) looks at each live command that j3
 * can see a process of, and gives what it found as signals to [apply]; it holds no lock while it looks:
 * - a command with no identity yet, while its agent lives: its root, a process that began under the agent in
 *   the time of its call and that the writers of its output file confirm ([rootOfCommand]);
 * - a command with an identity that lives: the members retained under it ([retain]). While the system does not give
 *   the start of its process, no signal can be sent, and the entry says so ([LiveSignal.StartUnknown]);
 * - a command whose identity is gone: one more read of the record ([readRound]), then [LiveSignal.ProcessGone] with
 *   the number of that read, which ends the entry only when the read succeeded (the record's own end wins).
 * A failed or ambiguous look changes nothing. Nothing ends by its age. Subagents and Codex commands have no process
 * of their own here. Reads processes: not for the UI thread.
 */
class LiveCheck(
  private val table: ProcessTable,
  private val entries: () -> List<LiveEntry>,
  /** The identity of the living agent of the connection [Owner]; null when it is gone, or has no process j3 knows. */
  private val agentOf: (Owner) -> ProcIdentity?,
  private val sessionId: () -> String?,
  /** The number of successful reads of the record of the connection [Owner] so far. */
  private val reads: (Owner) -> Long,
  /** One more read of the record of the connection [Owner], done when it returns; null when no reader of that record runs. */
  private val readRound: suspend (Owner) -> ReadOutcome?,
  private val retained: (String) -> Set<ProcIdentity>,
  private val retain: (String, Set<ProcIdentity>) -> Unit,
  private val apply: (LiveSignal) -> Unit,
  private val now: () -> Long = System::currentTimeMillis,
  /**
   * The agent's tool calls that can start a process, each by its key with its time (to now while it runs): a
   * process that began in the time of another call is not a command's root.
   */
  private val calls: () -> List<Pair<String, CallWindow>> = { emptyList() },
) {
  /** How much the time of a call is made wider when its process is looked for ([rootOfCommand]). */
  @Volatile var slackBeforeMs = ROOT_SLACK_BEFORE_MS
  @Volatile var slackAfterMs = ROOT_SLACK_AFTER_MS

  /** The entries that the check looks at. */
  fun watched(): List<LiveEntry> = entries().filter { it.state.live && it.kind == LiveKind.COMMAND && it.provider != LiveProvider.CODEX }

  suspend fun once() {
    val callWindows by lazy(LazyThreadSafetyMode.NONE) { calls() }
    for (entry in watched()) {
      val identity = entry.identity
      if (identity == null) {
        val agent = agentOf(entry.owner) ?: continue
        // With no time of its call, j3 cannot tell its process from another command's: no authority.
        val window = entry.callWindow ?: continue
        val all = entries()
        val others = all.filter { it.key != entry.key && it.kind == LiveKind.COMMAND && it.provider == LiveProvider.CLAUDE }
        val otherTimes = others.mapNotNull { it.callWindow } + callWindows.filter { it.first != entry.toolKey }.map { it.second }
        val found = rootOfCommand(table, agent, entry.outputPath, entry.taskId, sessionId(), window, otherTimes, now(), slackBeforeMs, slackAfterMs)
        val root = (found as? Observed.Complete)?.value ?: continue
        // A process that is another entry's root, or that runs under one, is never a second one's.
        val handle = freshHandle(table, root) ?: continue
        if (others.any { o -> o.identity != null && (o.identity == root || root in retained(o.key) || descends(handle, o.identity)) }) continue
        apply(LiveSignal.ProcessSeen(entry.key, entry.owner, root, now()))
        retain(entry.key, retainedMembers(table, root, setOf(root), forbiddenPids(table, agent)))
        continue
      }
      val handle = table.of(identity.pid)
      // A living process whose start the system does not give now proves nothing either way.
      if (handle != null && handle.alive() && handle.start == null) {
        if (!entry.startUnknown) apply(LiveSignal.StartUnknown(entry.key, entry.owner))
        continue
      }
      if (handle != null && handle.alive() && handle.start == identity.start) {
        if (entry.startUnknown) apply(LiveSignal.ProcessSeen(entry.key, entry.owner, identity, now()))
        retain(entry.key, retainedMembers(table, identity, retained(entry.key) + identity, forbiddenPids(table, agentOf(entry.owner))))
        continue
      }
      // Gone: the record of its connection is read once more, so an end that it tells wins over the check.
      val seen = reads(entry.owner)
      val read = readRound(entry.owner)
      // A restored command, or one whose agent went, has no reader of its record: its process gone is all that can be known.
      val noRecord = entry.provider == LiveProvider.RESTORED || !entry.agentAlive
      val after = if (read == null) (if (noRecord) seen + 1 else null) else read.reads.takeIf { read.ok }
      apply(LiveSignal.ProcessGone(entry.key, entry.owner, identity, now(), seen, after))
      // Members that outlive the root stay retained for a stop that runs (#79 Call 7).
      retain(entry.key, retainedMembers(table, identity, retained(entry.key), forbiddenPids(table, agentOf(entry.owner))))
    }
  }
}
