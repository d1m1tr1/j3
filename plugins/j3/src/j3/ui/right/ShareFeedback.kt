package j3.ui.right

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import j3.code.RootIdentity
import j3.code.rootIdentity
import j3.projects.RemovedProjects
import j3.projects.hiddenByRemoval
import j3.pulls.PullFeedback
import j3.pulls.PullsService
import j3.pulls.feedbackMatches
import j3.pulls.lineBasis
import j3.pulls.pullFeedback
import j3.pulls.pullUrlOk
import j3.sessions.ThreadSessions
import j3.talk.WorkCheckout
import j3.talk.workCheckout
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.nio.file.Path
import java.text.MessageFormat
import java.util.ResourceBundle
import java.util.UUID
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel

private val feedbackWords by lazy { ResourceBundle.getBundle("messages.J3Feedback") }

private fun words(key: String, vararg args: String): String = MessageFormat.format(feedbackWords.getString(key), *args)

internal data class FeedbackTarget(
  val id: String, val project: String, val folder: String, val branch: String?, val slug: String, val number: Int, val review: Boolean,
)

internal fun feedbackTarget(thread: J3Thread?): FeedbackTarget? {
  if (thread == null || thread.archivedAt != null) return null
  val review = thread.reviewOfPull
  val pull = thread.pull
  if (review == null && thread.branch.isNullOrBlank()) return null
  val number = review?.number ?: pull?.number ?: return null
  val url = review?.url ?: pull?.url ?: return null
  val slug = review?.slug ?: url.removePrefix("https://github.com/").substringBefore("/pull/")
  if (!pullUrlOk(url, slug, number)) return null
  return FeedbackTarget(thread.id, thread.projectPath, thread.workDir, thread.branch, slug, number, review != null)
}

internal data class FeedbackPlace(val checkout: WorkCheckout, val identity: RootIdentity)

internal enum class ShareResult { CANCELLED, CHANGED, FAILED, SAVED, WRITE_FAILED }

/** Read once. Only the snapshot the user saw can enter the thread. */
internal suspend fun shareFeedback(
  target: FeedbackTarget, current: () -> J3Thread?, place: () -> FeedbackPlace?, read: () -> PullFeedback?,
  confirm: suspend (PullFeedback, String) -> Boolean, save: (PullFeedback) -> Boolean,
): ShareResult {
  val before = place() ?: return ShareResult.CHANGED
  val revision = before.checkout.revision ?: return ShareResult.CHANGED
  if ((!target.review && target.branch != before.checkout.branch) || feedbackTarget(current()) != target) return ShareResult.CHANGED
  val feedback = read() ?: return ShareResult.FAILED
  fun valid(): Boolean {
    if (place() != before) return false
    val thread = current() ?: return false
    return feedbackTarget(thread) == target && feedbackMatches(thread, feedback)
  }
  if (!valid()) return ShareResult.CHANGED
  if (!confirm(feedback, revision)) return ShareResult.CANCELLED
  if (!valid()) return ShareResult.CHANGED
  return if (save(feedback)) ShareResult.SAVED else ShareResult.WRITE_FAILED
}

internal fun feedbackPreview(feedback: PullFeedback): String = buildString {
  appendLine(words("comments", feedback.comments.size.toString()))
  if (feedback.commentsPartial) appendLine(words("comments.partial"))
  for (comment in feedback.comments) {
    appendLine()
    val labels = listOfNotNull(
      comment.path?.let { path -> comment.line?.let { "$path:$it" } ?: path },
      comment.side, comment.lineBasis?.let { words("line.$it") }, comment.commit?.let { words("comment.commit", it) },
      words("outdated").takeIf { comment.outdated }, words("resolved").takeIf { comment.resolved },
    )
    if (labels.isNotEmpty()) appendLine(labels.joinToString(" · "))
    for (line in comment.text.lineSequence()) appendLine("  > $line")
  }
  appendLine()
  appendLine(words("checks", feedback.checks.size.toString()))
  if (feedback.checksPartial) appendLine(words("checks.partial"))
  for (check in feedback.checks) appendLine(listOfNotNull(check.conclusion, check.status, check.name).joinToString(" · "))
}

private class FeedbackDialog(project: Project, private val feedback: PullFeedback, private val local: String) : DialogWrapper(project, false) {
  init {
    title = words("title")
    setOKButtonText(words("share"))
    init()
  }

  override fun createActions(): Array<Action> {
    okAction.putValue(DEFAULT_ACTION, null)
    cancelAction.putValue(DEFAULT_ACTION, true)
    return arrayOf(cancelAction, okAction)
  }

  override fun getPreferredFocusedComponent(): JComponent? = getButton(cancelAction)

  override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, KitSwing.space(KitSpace.s2))).apply {
    isOpaque = false
    add(JPanel(VerticalLayout(KitSpace.s1)).apply {
      isOpaque = false
      add(plainText().apply {
        font = KitSwingType().bodyStrong
        text = "${feedback.slug} #${feedback.number} · ${feedback.branch} · ${feedback.head}"
      })
      if (local != feedback.head) add(plainText().apply { text = words("different", local.take(12)) })
      add(plainText().apply {
        foreground = KitSwing.color(KitColor.InkMuted)
        text = words("external")
      })
    }, BorderLayout.NORTH)
    val preview = plainText().apply {
      isFocusable = true
      border = JBUI.Borders.empty(KitSpace.s3)
      text = feedbackPreview(feedback)
      caretPosition = 0
    }
    add(JBScrollPane(preview).apply {
      preferredSize = JBUI.size(540, 280)
      viewport.background = KitSwing.color(KitColor.SurfaceIsland)
    }, BorderLayout.CENTER)
    add(plainText().apply { text = words("scope") }, BorderLayout.SOUTH)
  }
}

/** Each selection owns its pending request. Switching away and back invalidates the old dialog. */
internal class FeedbackRow(
  private val project: Project, private val scope: CoroutineScope, private val selectedId: () -> String?,
) : JPanel(VerticalLayout(KitSpace.s1)) {
  @Volatile private var shown: FeedbackTarget? = null
  private val link = ActionLink(words("review")) { start() }.apply {
    foreground = KitSwing.color(KitColor.Link)
    font = KitSwingType().secondary
  }
  private val problem = plainText().apply {
    foreground = KitSwing.color(KitColor.Danger)
    isVisible = false
  }

  init {
    isVisible = false
    isOpaque = false
    add(JPanel(BorderLayout()).apply { isOpaque = false; add(link, BorderLayout.WEST) })
    add(problem)
  }

  fun display(thread: J3Thread?) {
    val target = feedbackTarget(thread)
    if (target == shown) return
    shown = target
    isVisible = target != null
    if (target != null) reset(target)
  }

  private fun reset(target: FeedbackTarget) {
    problem.isVisible = false
    link.text = if (target.review) words("review.pull", target.number.toString()) else words("review")
    link.isEnabled = true
  }

  private fun start() {
    val target = shown ?: return
    fun selected() = scope.isActive && !project.isDisposed && shown === target && selectedId() == target.id
    if (!link.isEnabled || !selected()) return
    link.isEnabled = false
    link.text = words("loading")
    problem.isVisible = false
    val store = ThreadSessions.getInstance().store
    val pulls = project.service<PullsService>()
    scope.launch {
      val result = try {
        withContext(Dispatchers.IO) {
          shareFeedback(
            target,
            current = { store.get(target.id).takeIf { selected() } },
            place = location@{
              if (!selected() || hiddenByRemoval(target.project, RemovedProjects().list().toSet())) return@location null
              val identity = rootIdentity(Path.of(target.folder)) ?: return@location null
              val checkout = workCheckout(target.folder) ?: return@location null
              if (checkout.root != identity.real || pulls.slugOf(target.folder) != target.slug) return@location null
              FeedbackPlace(checkout, identity)
            },
            read = { pulls.gh.pullFeedback(target.folder, target.slug, target.number) },
            confirm = { snapshot, local ->
              withContext(Dispatchers.EDT) { selected() && FeedbackDialog(project, snapshot, local).showAndGet() }
            },
            save = { snapshot ->
              val title = words("shared", target.number.toString(), snapshot.head.take(12))
              val item = TranscriptItem.Notice("feedback-${UUID.randomUUID()}", title, false, feedback = snapshot)
              store.appendFeedback(target.id, item) { selected() && feedbackTarget(it) == target }
            },
          )
        }
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        ShareResult.FAILED
      }
      if (!selected()) return@launch
      reset(target)
      val error = when (result) {
        ShareResult.CANCELLED, ShareResult.SAVED -> null
        ShareResult.FAILED -> "read.failed"
        ShareResult.CHANGED -> "changed"
        ShareResult.WRITE_FAILED -> "save.failed"
      }
      if (error != null) {
        problem.text = words(error)
        problem.isVisible = true
      }
      revalidate()
      repaint()
    }
  }
}
