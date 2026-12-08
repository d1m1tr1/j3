package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.ProjectChoice

/**
 * What the chat of one thread takes from the store and from the project list: its thread, its transcript, every
 * thread (a continued or reviewed thread, a project that has begun) and the projects. The store gives the same
 * object for what did not change, so [sameAs] compares by identity and never reads a whole transcript.
 */
internal class StoreLook(
  val thread: J3Thread?,
  val transcript: List<TranscriptItem>,
  val threads: List<J3Thread>,
  val projects: List<ProjectChoice>,
) {
  /** True when [other] was taken from a store that has not changed for this chat since. */
  fun sameAs(other: StoreLook?): Boolean =
    other != null && thread === other.thread && transcript === other.transcript && projects == other.projects &&
    threads.size == other.threads.size && threads.indices.all { threads[it] === other.threads[it] }

  companion object {
    /** Takes the look. A transcript that is not in memory is read here, once, as the chat needs it anyway. */
    fun of(store: ThreadStore, threadId: String, projects: List<ProjectChoice>): StoreLook {
      val thread = store.get(threadId)
      return StoreLook(thread, if (thread == null) emptyList() else store.transcript(threadId), store.list(), projects)
    }
  }
}
