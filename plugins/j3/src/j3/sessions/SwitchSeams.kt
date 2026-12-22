package j3.sessions

/** The steps of a handover and of a change of agent at which a test can hold a session, or see its files as a crash would leave them. */
internal enum class SwitchStep {
  /** The handover is on the disk with the message, and nothing was sent. */
  RECORDED,

  /** The connection asks whether the message may still go. */
  CLAIMING,

  /** The agent showed its first work on the message, and the handover is noted as taken. */
  WORKED,

  /** The thread is about to be written. */
  COMMITTING,

  /** The change of agent holds its locks, and the thread is written next. */
  CHANGING,
}

/** The hook of a test at each [SwitchStep]. The app never sets [at], and then a step does nothing. */
internal class SwitchSeams {
  @Volatile var at: (suspend (SwitchStep) -> Unit)? = null

  suspend fun reached(step: SwitchStep) {
    at?.invoke(step)
  }
}
