package j3.ui.right

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Remembers what was picked in Changes and in Files for each thread. It is safe to use from several threads at once. */
class RightPanelController(
  /** Brings the Changes window up. */
  private val showChanges: () -> Unit = {},
) {
  private val _changes = MutableStateFlow<Map<String, ChangesChoice>>(emptyMap())

  /** What was picked in Changes for each thread that had something picked. */
  val changes: StateFlow<Map<String, ChangesChoice>> = _changes

  fun choiceOf(threadId: String): ChangesChoice = _changes.value[threadId] ?: ChangesChoice()

  fun choose(threadId: String, change: (ChangesChoice) -> ChangesChoice) = _changes.update { all -> all + (threadId to change(all[threadId] ?: ChangesChoice())) }

  /**
   * Brings Changes up for a file of [threadId] asked for from elsewhere: [path] relative to the thread's folder,
   * in [scope], since the thread started unless asked otherwise. With no [path], [notice] says why the file is not shown.
   */
  fun showFile(threadId: String, path: String?, notice: String?, scope: ChangeScope = ChangeScope.SINCE_START) {
    // The group of the file is opened: the file is in sight.
    choose(threadId) { it.copy(scope = scope, selected = path ?: it.selected, notice = notice, collapsed = path?.let { asked -> groupOf(asked) }?.let { group -> it.collapsed - group } ?: it.collapsed) }
    showChanges()
  }

  private val _files = MutableStateFlow<Map<String, String>>(emptyMap())

  /** The file picked in the Files tab of each thread that had one picked, as a path from the top of the thread's folder. */
  val files: StateFlow<Map<String, String>> = _files

  fun fileOf(threadId: String): String? = _files.value[threadId]

  fun pickFile(threadId: String, path: String) = _files.update { it + (threadId to path) }

  private val _shows = MutableStateFlow<Map<String, FilesShow>>(emptyMap())

  /** What the Files window lists for each thread that had something else than everything picked. */
  val shows: StateFlow<Map<String, FilesShow>> = _shows

  fun showOf(threadId: String): FilesShow = _shows.value[threadId] ?: FilesShow.ALL

  fun show(threadId: String, show: FilesShow) = _shows.update { if (show == FilesShow.ALL) it - threadId else it + (threadId to show) }

  private val _commitDrafts = MutableStateFlow<Map<String, CommitDraft>>(emptyMap())

  /** What is typed for the next commit of each thread that has something typed. In memory only: a restart loses it. */
  val commitDrafts: StateFlow<Map<String, CommitDraft>> = _commitDrafts

  fun commitDraftOf(threadId: String): CommitDraft = _commitDrafts.value[threadId] ?: CommitDraft()

  fun draftCommit(threadId: String, draft: CommitDraft) = _commitDrafts.update { if (draft == CommitDraft()) it - threadId else it + (threadId to draft) }

  /**
   * Puts [message], the message of the last commit, into the box of [threadId]: only while Amend is ticked and the
   * box is empty, decided in one step with the writing. Words typed meanwhile stay. Says whether it was put there.
   */
  /** Puts a generated [message] into the box of [threadId] in one step with the look: only while the box still holds [expected] and that is blank. */
  fun putGenerated(threadId: String, expected: String, message: String): Boolean {
    var put = false
    _commitDrafts.update { all ->
      val now = all[threadId] ?: CommitDraft()
      put = now.message == expected && expected.isBlank()
      if (put) all + (threadId to now.copy(message = message)) else all
    }
    return put
  }

  fun fillCommitMessage(threadId: String, message: String): Boolean {
    var filled = false
    _commitDrafts.update { all ->
      val now = all[threadId] ?: CommitDraft()
      filled = now.amend && now.message.isBlank()
      if (filled) all + (threadId to now.copy(message = message)) else all
    }
    return filled
  }

  /** Forgets every thread that is not among [threadIds]. */
  fun retain(threadIds: Set<String>) {
    _commitDrafts.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
    _shows.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
    _files.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
    _changes.update { all -> if (all.keys.all { it in threadIds }) all else all.filterKeys { it in threadIds } }
  }
}
