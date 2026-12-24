package j3.ui.chat

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import j3.pulls.GhResult
import j3.pulls.PullReview
import j3.pulls.PullsService
import j3.threads.TranscriptItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * `Review PR #45` (board `NewThread`) and `Post comment to PR #45` (board `Ship`, 4): a read-only review thread of
 * the reviewer agent, given the pull request's title, body and diff as a quote; a comment goes out only on the
 * press of `Post comment` under its exact text. Every `gh` call is off the UI thread.
 */
@Service(Service.Level.PROJECT)
internal class PullReviews(private val project: Project, private val scope: CoroutineScope) {
  private val store get() = j3.sessions.ThreadSessions.getInstance().store
  private val pulls get() = project.service<PullsService>()

  /** The card of the new-thread form of [threadId]: `Review PR #45`, for the newest open pull request read for its project, and what a press does. */
  fun card(threadId: String): Pair<StartCard, UnderPress>? {
    val thread = store.get(threadId) ?: return null
    if (j3.threads.Scratch.isScratch(thread.projectPath)) return null
    // The rows and the repository they were read for, from one reading: a number is never put with another repository.
    val (slug, rows) = pulls.openRead(thread.projectPath) ?: return null
    val (card, number) = j3.pulls.reviewPullCard(rows) ?: return null
    // The card names nobody: each press asks who reviews, and the pick starts the review.
    return card to { host, bounds ->
      project.service<j3.ui.panel.ReviewerPicks>().pickForPull(threadId, number, host, bounds) { reviewer, known -> start(threadId, number, slug, reviewer, known) }
    }
  }

  /**
   * The agent [reviewer] was picked for `Review PR #N` on the form of [formId]: the pull request is read (`gh pr view`, `gh pr diff`), a
   * review thread of the reviewer is made, linked to it, and [send] gives the reviewer the prompt — the press is the
   * user's ask, as Review's is. A failure is one line in the form's thread.
   */
  fun start(formId: String, number: Int, cardSlug: String, reviewer: j3.agents.AgentDefinition, known: Set<j3.permissions.PermissionMode>?,
            send: (threadId: String, prompt: String) -> Unit = { id, prompt -> project.service<j3.ui.panel.ReviewerPicks>().send(id, prompt) }) {
    scope.launch(Dispatchers.IO) {
      val form = store.get(formId) ?: return@launch
      val folder = form.projectPath
      fun say(text: String) = try { store.append(formId, TranscriptItem.Notice("pr-review-${System.nanoTime()}", text, isError = true)) } catch (_: Exception) {}
      val slug = pulls.slugOf(folder)
      j3.pulls.pullReviewRefusal(cardSlug, slug)?.let { return@launch say(it) }
      if (slug == null) return@launch
      val view = pulls.gh.view(folder, slug, number)
      if (view is GhResult.Problem) return@launch say(j3.pulls.ghSentence(view.problem))
      val (pull, body) = j3.pulls.parsePullView((view as GhResult.Done).output, slug, number) ?: return@launch say(j3.pulls.GH_UNREAD)
      val (diff, diffCut) = when (val read = pulls.gh.diff(folder, slug, number)) {
        is GhResult.Done -> read.output to read.cut
        is GhResult.Problem -> return@launch say(j3.pulls.ghSentence(read.problem))
      }
      val made = makePullReview(store, folder, reviewer, pull, slug, known)
      send(made, j3.pulls.pullReviewPrompt(pull, body, diff, folderAtHead = false, diffCut = diffCut))
      withContext(Dispatchers.EDT) { if (!project.isDisposed) project.service<j3.ui.ThreadsController>().actions.open(made) }
    }
  }

  /**
   * The press of `Post comment` for the review thread [threadId], under the exact [text] it showed: `gh pr comment`
   * with the text on its input. The thread says how it went, in one line. Each confirmation posts once; the posts of a thread go one after another.
   */
  fun post(threadId: String, text: String, confirmation: String) {
    if (text.isBlank()) return
    scope.launch(Dispatchers.IO) {
      // Once for that confirmation, ever, and one post of a thread at a time: a late or repeated call posts nothing.
      posts.post(confirmation, threadId) {
        val thread = store.get(threadId) ?: return@post
        val review = thread.reviewOfPull ?: return@post
        // gh is a process that blocks: on the IO threads, as the post itself is.
        val said = when (val posted = pulls.gh.comment(thread.workDir, review.slug, review.number, text)) {
          is GhResult.Done -> j3.pulls.postedNotice(review.number)
          is GhResult.Problem -> j3.pulls.notPostedNotice(posted.problem)
        }
        store.append(threadId, TranscriptItem.Notice("pr-post-${System.nanoTime()}", said, isError = said != j3.pulls.postedNotice(review.number)))
      }
    }
  }

  /** The posts of comments: each confirmation once, one thread's in turn. */
  private val posts = j3.pulls.PostTurns()
}

/**
 * The review thread of [pull] in [slug], of the [reviewer], in [folder]: read-only as every review thread is
 * ([j3.threads.J3Thread.isReview]), titled `Review PR #45: …`. Its id.
 */
internal fun makePullReview(store: j3.threads.ThreadStore, folder: String, reviewer: j3.agents.AgentDefinition, pull: j3.pulls.Pull, slug: String, known: Set<j3.permissions.PermissionMode>? = null): String {
  val mode = j3.review.reviewMode(reviewer, known)
  return store.create(
    folder, reviewer.id, null, j3.pulls.pullReviewTitle(pull.number, pull.title), wantsWorktree = false, permissionMode = mode,
    modeBeforePlan = j3.permissions.PermissionMode.SUPERVISED.takeIf { mode == j3.permissions.PermissionMode.PLAN },
    review = j3.threads.ReviewMark(ofPull = PullReview(pull.number, slug, pull.url, pull.title), reviewer = j3.sessions.identityOf(reviewer)),
  ).id
}
