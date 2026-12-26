package j3.ui.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.impl.DiffRequestPanelImpl
import com.intellij.diff.impl.ui.DiffHeaderToolbarPanel
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.tools.simple.SimpleDiffTool
import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.tools.util.PrevNextDifferenceIterable
import com.intellij.diff.tools.util.base.DiffViewerBase
import com.intellij.diff.tools.util.base.DiffViewerListener
import com.intellij.diff.tools.util.base.IgnorePolicy
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder.TextDiffSettings
import com.intellij.diff.util.DiffUserDataKeysEx
import com.intellij.diff.util.Side
import com.intellij.ide.DataManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.form
import j3.review.commentTarget
import j3.sessions.ThreadSessions
import j3.threads.ThreadState
import j3.ui.chat.J3_DIFF_PATH
import j3.ui.chat.J3_DIFF_THREAD
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.panel.ThreadPanelController
import j3.ui.panel.ThreadPanelState
import j3.ui.right.ActionView
import j3.ui.right.CHANGES_ACTION_IDS
import j3.ui.right.CHANGES_COLLAPSE
import j3.ui.right.CHANGES_COMMENT
import j3.ui.right.CHANGES_NEXT
import j3.ui.right.CHANGES_OPEN
import j3.ui.right.CHANGES_OPTIONS
import j3.ui.right.CHANGES_PREVIOUS
import j3.ui.right.ChangeScope
import j3.ui.right.ChangesActionsState
import j3.ui.right.ChangesIconButton
import j3.ui.right.CommentLines
import j3.ui.right.J3_RIGHT_PANEL
import j3.ui.right.changeTree
import j3.ui.right.changesActions
import j3.ui.right.changesGrouped
import j3.ui.right.changesShortcuts
import j3.ui.right.commentLines
import j3.ui.right.commentRange
import j3.ui.right.groupOf
import j3.ui.right.openInEditor
import j3.ui.right.plainText
import j3.ui.right.scopeLabel
import j3.ui.right.scopeShown
import j3.ui.windows.HeaderChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.GridLayout
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** The diff that is on screen: comments are made on this one, whatever is chosen by then. */
private class ShownDiff(val threadId: String, val workDir: String, val path: String, val before: String, val after: String, val scope: ChangeScope, val base: String, val root: String)

/**
 * The diff of a thread as an editor tab, as board 2 draws it: a toolbar, a label over each side, the two sides of
 * the file that is chosen in Changes, and a footer. Both sides are read-only texts. The tab follows what is chosen
 * for its own thread and nothing else: with no diff to show it says a plain sentence.
 * Made and used on the UI thread; git and the disk are read off it. What it makes ends when it is disposed.
 */
internal class DiffTab(private val project: Project, private val file: DiffTabFile) : JPanel(BorderLayout()), Disposable {
  val threadId: String get() = file.threadId

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
  private val controller = project.service<ThreadPanelController>()
  private val sessions = ThreadSessions.getInstance()

  /** The six actions of the diff, each with the action of its id. [refreshToolbar] makes them say what [changesActions] says. */
  private val buttons: List<ChangesIconButton> = CHANGES_ACTION_IDS.mapNotNull { id -> ActionManager.getInstance().getAction(id)?.let { ChangesIconButton(id, it) } }
  private var shortcuts: Map<String, String> = emptyMap()
  private val position = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary; border = JBUI.Borders.emptyRight(KitSpace.s2) }
  private val scopeChoice = HeaderChoice { showScopes(it) }.apply {
    font = KitSwingType().body
    foreground = KitSwing.color(KitColor.Ink)
    toolTipText = "Which changes are compared"
  }
  private val layoutPick = j3.ui.J3Tabs { pickLayout(DiffLayout.entries[it]) }.apply { show(DiffLayout.entries.map { j3.ui.TabWord(it.label, tip = "How the two sides are laid out") }, 0) }
  private val whitespace = reviewButton("Ignore whitespace", small = true).apply {
    toolTipText = "Hide whitespace-only changes"
    addActionListener { ignoreWhitespace(!on) }
  }
  private val viewedBox = JBCheckBox("Viewed").apply {
    isOpaque = false
    font = KitSwingType().secondary
    foreground = KitSwing.color(KitColor.InkMuted)
    addActionListener { if (!filling) path?.let { controller.setViewed(threadId, it, isSelected) } }
  }
  private fun icons(ids: List<String>, into: JPanel) = buttons.filter { it.id in ids }.forEach { into.add(it) }

  // One line: what does not fit gives way ([toolbarFit]). When even that is not enough, as with a very long name of
  // a branch in the scope, the rest goes on in a second line and nothing is cut off.
  private val barLeft = JPanel(com.intellij.util.ui.WrapLayout(FlowLayout.LEFT, KitSwing.space(KitSpace.s1), KitSwing.space(KitSpace.s1))).apply {
    isOpaque = false
    icons(listOf(CHANGES_PREVIOUS, CHANGES_NEXT), this)
    add(position)
    add(scopeChoice)
    add(layoutPick)
    add(whitespace)
  }
  private val barRight = JPanel(FlowLayout(FlowLayout.RIGHT, KitSwing.space(KitSpace.s1), KitSwing.space(KitSpace.s1))).apply {
    isOpaque = false
    icons(listOf(CHANGES_COMMENT, CHANGES_OPEN, CHANGES_COLLAPSE, CHANGES_OPTIONS), this)
    add(viewedBox)
  }
  private val toolbar = JPanel(BorderLayout()).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.stroke.value.toInt(), KitSpace.s1_5))
    add(barLeft, BorderLayout.CENTER)
    add(barRight, BorderLayout.EAST)
    addComponentListener(object : java.awt.event.ComponentAdapter() {
      override fun componentResized(e: java.awt.event.ComponentEvent) = fitToolbar()
    })
  }

  /** Where the user is, in words and in numbers alone: the toolbar says the one it has room for. */
  private var positionWords = ""
  private var positionNumbers = ""

  /** What the toolbar draws at the width it has now. */
  private var fit = ToolbarFit(true, PositionShown.FULL)

  /** Draws in the toolbar what it has room for, so that it stays one line. */
  private fun fitToolbar() {
    val metrics = position.getFontMetrics(position.font)
    val gap = KitSwing.space(KitSpace.s1)
    val pad = KitSwing.space(KitSpace.s2)
    val words = if (positionWords.isEmpty()) 0 else metrics.stringWidth(positionWords) + pad
    val numbers = if (positionNumbers.isEmpty()) 0 else metrics.stringWidth(positionNumbers) + pad
    // Everything at its full size: the parts of the left, each with the gap after it, and the right as it is.
    val parts = barLeft.components.filter { it !== position && it !== whitespace && it.isVisible }.map { it.preferredSize.width } + listOfNotNull(words.takeIf { it > 0 }, whitespace.preferredSize.width)
    val insets = toolbar.insets
    val full = parts.sum() + gap * (parts.size + 1) + barRight.preferredSize.width + insets.left + insets.right
    fit = toolbarFit(toolbar.width, full, whitespace.preferredSize.width + gap, words - numbers)
    position.text = when (fit.position) {
      PositionShown.FULL -> positionWords
      PositionShown.SHORT -> positionNumbers
      PositionShown.NONE -> ""
    }
    position.isVisible = position.text.isNotEmpty()
    position.toolTipText = positionWords.ifEmpty { null }
    whitespace.isVisible = fit.whitespace
    barLeft.revalidate()
  }

  private fun sideLabel() = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val leftLabel = sideLabel()
  private val rightLabel = sideLabel()
  private val oneLabel = sideLabel()
  private val labelCards = CardLayout()
  private val labels = JPanel(labelCards).apply {
    border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s1, KitSpace.s3))
    add(JPanel(GridLayout(1, 2, KitSwing.space(KitSpace.s3), 0)).apply { isOpaque = false; add(leftLabel); add(rightLabel) }, DiffLayout.SIDE_BY_SIDE.name)
    add(oneLabel, DiffLayout.UNIFIED.name)
  }

  private val cards = CardLayout()
  private val center = JPanel(cards)
  private val message = plainText().apply { border = JBUI.Borders.empty(KitSpace.s4); foreground = KitSwing.color(KitColor.InkMuted) }
  private val diffHolder = JPanel(BorderLayout())

  /** A changed picture: Before and After side by side (board `Viewers`). */
  private val picturesHolder = JPanel(BorderLayout())

  private val commentTitle = JBLabel().apply { foreground = KitSwing.color(KitColor.Ink); font = KitSwingType().secondary }
  private val commentText = JBTextArea(2, 20).apply {
    lineWrap = true
    wrapStyleWord = true
    font = KitSwingType().body
    foreground = KitSwing.color(KitColor.Ink)
    background = KitSwing.color(KitColor.SurfaceFrame)
    border = JBUI.Borders.empty(KitSpace.s1_5, KitSpace.s2)
  }
  private val addButton = reviewButton("Add to message", main = true).apply { standsOn = KitSwing.color(KitColor.SurfaceSunken); toolTipText = "Attach to the next message"; addActionListener { addComment(sendNow = false) } }
  private val sendNowButton = reviewButton("Send now").apply { standsOn = KitSwing.color(KitColor.SurfaceSunken); toolTipText = "Send this comment to the agent now"; addActionListener { addComment(sendNow = true) } }
  private val cancelButton = reviewButton("Cancel", bare = true).apply { standsOn = KitSwing.color(KitColor.SurfaceSunken); toolTipText = "Cancel"; addActionListener { closeComment() } }

  /** `Cancel` as an ✕ in the corner of the box, for a box with no room for the word ([commentRow]). */
  private val cancelCorner = reviewButton("✕", bare = true).apply {
    standsOn = KitSwing.color(KitColor.SurfaceSunken)
    compact = true
    toolTipText = "Cancel"
    isVisible = false
    addActionListener { closeComment() }
  }

  /** Sizes the buttons of the box for the width it has, so that they stay one line. */
  private fun fitCommentRow(boxWidth: Int) {
    val row = commentRow((boxWidth / com.intellij.ui.scale.JBUIScale.scale(1f)).toInt())
    addButton.compact = row.compact
    sendNowButton.compact = row.compact
    cancelButton.compact = row.compact
    cancelButton.isVisible = !row.cancelInCorner
    cancelCorner.isVisible = row.cancelInCorner
  }

  /** The box of a comment as board 2 draws it: an accent outline on a recessed surface, the lines it is about, two rows of text and its buttons. */
  private val commentCard = object : JPanel(BorderLayout(0, KitSwing.space(KitSpace.s1_5))) {
    init {
      isOpaque = false
      border = JBUI.Borders.empty(KitSpace.s2, KitSpace.s3)
      add(JPanel(BorderLayout()).apply {
        isOpaque = false
        add(commentTitle, BorderLayout.CENTER)
        add(cancelCorner, BorderLayout.EAST)
      }, BorderLayout.NORTH)
      add(object : JPanel(BorderLayout()) {
        init {
          isOpaque = false
          border = JBUI.Borders.empty(j3.ui.kit.FOCUS_RING)
          add(commentText, BorderLayout.CENTER)
          commentText.addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
            override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
          })
        }

        override fun paintComponent(g: java.awt.Graphics) {
          val edge = if (commentText.isFocusOwner) KitColor.FocusRing else KitColor.Border
          rounded(g, this, KitSwing.color(KitColor.SurfaceFrame), KitSwing.color(edge), KitRadius.control, commentText.isFocusOwner)
        }
      }, BorderLayout.CENTER)
      // One line down to a box of [COMMENT_ROW_CANCEL]: in a narrow side the buttons are smaller, and then `Cancel`
      // goes to the corner. In a box too narrow even for the two that are left they go on in a second line: none is cut off.
      add(JPanel(com.intellij.util.ui.WrapLayout(FlowLayout.LEFT, KitSwing.space(KitSpace.s1_5), KitSwing.space(KitSpace.s1))).apply {
        isOpaque = false
        // The layout puts its gap before the first button too: the first button stands at the edge of the box.
        border = javax.swing.BorderFactory.createEmptyBorder(0, -KitSwing.space(KitSpace.s1_5), 0, 0)
        add(addButton)
        add(sendNowButton)
        add(cancelButton)
      }, BorderLayout.SOUTH)
      addComponentListener(object : java.awt.event.ComponentAdapter() {
        override fun componentResized(e: java.awt.event.ComponentEvent) = fitCommentRow(width)
      })
    }

    override fun paintComponent(g: java.awt.Graphics) = rounded(g, this, KitSwing.color(KitColor.SurfaceSunken), KitSwing.color(KitColor.Accent), KitRadius.card)
  }

  /** The card with the room around it that the board gives it: it begins where the text of the lines begins. */
  private val commentBox = JPanel(BorderLayout()).apply {
    isOpaque = false
    border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s8 + KitSpace.s2, KitSpace.s1_5, KitSpace.s3)
    add(commentCard, BorderLayout.CENTER)
    isVisible = false
  }

  /** Where the box stands when the editor cannot hold it: directly under the diff. */
  private val commentUnder = JPanel(BorderLayout()).apply { isOpaque = false }

  /** The box in the editor, under the last line it is about, and the outline of those lines; null while it is closed or stands under the diff. */
  private var commentInlay: com.intellij.openapi.editor.Inlay<*>? = null
  private var commentOutline: Pair<Editor, com.intellij.openapi.editor.markup.RangeHighlighter>? = null

  private val chip = object : JBLabel() {
    init {
      foreground = KitSwing.color(KitColor.Ink)
      font = KitSwingType().secondary
      border = JBUI.Borders.empty(KitSpace.s0_5, KitSpace.s2)
      isVisible = false
    }

    override fun paintComponent(g: java.awt.Graphics) {
      rounded(g, this, KitSwing.color(KitColor.SurfaceControl), null, KitRadius.control)
      super.paintComponent(g)
    }
  }
  private val commentButton = reviewButton("Comment on lines").apply { isVisible = false; addActionListener { openComment(selectedLines()) } }
  private val askButton = reviewButton(ASK_FULL).apply { toolTipText = "Start a message about this file"; addActionListener { askAboutFile() } }
  private val status = JBLabel().apply { foreground = KitSwing.color(KitColor.InkMuted); font = KitSwingType().secondary }
  private val nextFileButton = reviewButton("Next file").apply { addActionListener { goToFile(forward = true) } }

  /** What the chip says in whole, and the number alone; what `Next file` says in whole, its key, and what it says under the pointer. */
  private var chipFull = ""
  private var chipCount = ""
  private var nextFull = "Next file"
  private var nextKey: String? = null
  private var nextTip: String? = null

  /** How the footer was last laid out. */
  private var footerFit: FooterFit? = null

  /**
   * The footer: the chip and `Comment on lines` at the left, the two buttons at the right, and the sentence in the
   * room between them. What each part says at the footer's width is [footerFit]'s to decide, so that no part lies
   * over another: it is asked again with every layout, which follows every change of width and of a part.
   */
  private inner class FooterLayout : java.awt.LayoutManager {
    private val gap get() = KitSwing.space(KitSpace.s2)
    private fun wide(part: javax.swing.JComponent, text: String): Int =
      if (!part.isVisible || text.isEmpty()) 0 else part.getFontMetrics(part.font).stringWidth(text) + part.insets.left + part.insets.right

    private fun widths() = FooterWidths(
      chip = wide(chip, chipFull), chipShort = wide(chip, chipCount), comment = wide(commentButton, commentButton.text.orEmpty()),
      status = wide(status, status.text.orEmpty()),
      ask = wide(askButton, ASK_FULL), askShort = wide(askButton, ASK_SHORT),
      next = wide(nextFileButton, nextFull), nextNoKey = wide(nextFileButton, NEXT_NO_KEY),
      nextIcon = if (!nextFileButton.isVisible) 0 else j3.ui.windows.J3Icons.NextFile.iconWidth + nextFileButton.insets.left + nextFileButton.insets.right,
    )

    private fun rowHeight() = listOf(chip, commentButton, askButton, nextFileButton, status).maxOf { it.preferredSize.height }

    private fun fitAt(parent: java.awt.Container): FooterFit {
      val box = parent.insets
      return footerFit(parent.width - box.left - box.right, widths(), gap)
    }

    override fun addLayoutComponent(name: String?, comp: java.awt.Component?) {}
    override fun removeLayoutComponent(comp: java.awt.Component?) {}
    override fun minimumLayoutSize(parent: java.awt.Container): java.awt.Dimension = preferredLayoutSize(parent).also { it.width = 0 }

    override fun preferredLayoutSize(parent: java.awt.Container): java.awt.Dimension {
      val box = parent.insets
      val rows = if (fitAt(parent).twoRows) 2 else 1
      return java.awt.Dimension(box.left + box.right, box.top + box.bottom + rows * rowHeight() + (rows - 1) * gap)
    }

    override fun layoutContainer(parent: java.awt.Container) {
      val fit = fitAt(parent)
      val rowsBefore = footerFit?.twoRows
      footerFit = fit
      fun say(label: javax.swing.JComponent, text: String, tip: String?) {
        when (label) {
          is JBLabel -> if (label.text != text) label.text = text
          is javax.swing.AbstractButton -> if (label.text != text) label.text = text
        }
        if (label.toolTipText != tip) label.toolTipText = tip
      }
      say(chip, if (fit.chipShort) chipCount else chipFull, chipFull.takeIf { fit.chipShort })
      say(askButton, if (fit.askShort) ASK_SHORT else ASK_FULL, "Start a message about this file")
      say(nextFileButton, when (fit.next) {
        NextShown.FULL -> nextFull
        NextShown.NO_KEY -> NEXT_NO_KEY
        NextShown.ICON -> NEXT_NO_KEY
      }, if (fit.next == NextShown.ICON && nextFileButton.isEnabled) "Next file" + (nextKey?.let { " ($it)" } ?: "") else nextTip)
      // With no room for its words the button is a picture; its tooltip says the words and the key.
      nextFileButton.picture = j3.ui.windows.J3Icons.NextFile.takeIf { fit.next == NextShown.ICON }
      // The whole sentence under the pointer when it is cut.
      status.toolTipText = status.text?.takeIf { it.isNotEmpty() && fit.status < wide(status, it) }
      val box = parent.insets
      val height = rowHeight()
      fun place(part: javax.swing.JComponent, x: Int, row: Int, width: Int) {
        val own = part.preferredSize.height
        part.setBounds(x, box.top + row * (height + gap) + (height - own) / 2, width, own)
      }
      // Each part is as wide as the fit counted it, whatever it said a moment ago; and a row that is wider than
      // the footer all the same, with large letters, has its widest parts cut, never laid over each other.
      val all = widths()
      val inner = parent.width - box.left - box.right
      val left = listOf(chip to (if (fit.chipShort) all.chipShort else all.chip), commentButton to all.comment)
      val middle = status to (if (status.text.isNullOrEmpty()) 0 else fit.status)
      val right = listOf(askButton to (if (fit.askShort) all.askShort else all.ask), nextFileButton to when (fit.next) {
        NextShown.FULL -> all.next
        NextShown.NO_KEY -> all.nextNoKey
        NextShown.ICON -> all.nextIcon
      })
      fun lay(parts: List<Pair<javax.swing.JComponent, Int>>, row: Int, fromRight: Int) {
        val cut = fitRow(parts.map { it.second }, gap, inner)
        var x = box.left
        val drawn = parts.zip(cut).filter { it.second > 0 }
        // The last [fromRight] parts stand at the right end of the row.
        val atRight = drawn.takeLast(minOf(fromRight, drawn.size))
        for ((part, width) in drawn - atRight.toSet()) {
          place(part.first, x, row, width)
          x += width + gap
        }
        var end = box.left + inner
        for ((part, width) in atRight.asReversed()) {
          place(part.first, end - width, row, width)
          end -= width + gap
        }
        for ((part, width) in parts.zip(cut)) if (width == 0) part.first.setBounds(0, 0, 0, 0)
      }
      if (fit.twoRows) {
        status.setBounds(0, 0, 0, 0)
        lay(left, 0, fromRight = 0)
        lay(right, 1, fromRight = 2)
      }
      else lay(left + middle + right, 0, fromRight = right.count { it.second > 0 })
      // The footer is another height with two rows: whoever lays it out is asked again.
      if (rowsBefore != null && rowsBefore != fit.twoRows) javax.swing.SwingUtilities.invokeLater { parent.revalidate() }
    }
  }

  private val footer = JPanel().apply {
    layout = FooterLayout()
    isOpaque = false
    border = JBUI.Borders.compound(JBUI.Borders.customLineTop(KitSwing.color(KitColor.Border)), JBUI.Borders.empty(KitSpace.s2, KitSpace.s3))
    add(chip); add(commentButton); add(status); add(askButton); add(nextFileButton)
  }

  /** How the two sides are laid out. Kept for the application. */
  private var layoutNow = diffLayout(PropertiesComponent.getInstance().getValue(LAYOUT_KEY))

  /** How this tab compares: its own, so the diffs of the platform and of other tabs keep theirs. */
  private val settings = TextDiffSettings()
  private var panel: DiffRequestPanelImpl? = null

  private val wanted = MutableStateFlow<DiffKey?>(null)
  private var thread: ThreadPanelState? = null
  private var shownScope: ChangeScope = ChangeScope.SINCE_START
  private var path: String? = null
  private var change: FileChange? = null
  private var files: List<FileChange> = emptyList()

  /** The files of the thread's own list, and what is uncommitted in each other repository of its place. */
  private var ownFiles: List<FileChange> = emptyList()
  private var otherReads: List<j3.changes.RepoChanges> = emptyList()

  /** The name of the repository of the file that is shown, when it is not the one the thread works in. */
  private var otherRepo: String? = null
  private var shown: ShownDiff? = null
  private var loaded: LoadedDiff? = null
  private var viewer: DiffViewerBase? = null

  /** The comment box is open for these lines of [shown]. */
  private var commenting: CommentLines? = null

  /** The record of the thread as last read, and whether it was read at all. Read off the UI thread, used on any. */
  @Volatile
  private var record: j3.threads.J3Thread? = null

  @Volatile
  private var recordRead = false

  /** True while the controls are filled from the state: a change made then is not the user's. */
  private var filling = false

  /** The file as it was, of the last diff read: it does not change while the thread, the commit and the path stay. */
  private var beforeKept: Pair<List<String>, String?>? = null

  init {
    // A tab that is not shown still counts toward the least width of its editor window: a long label of a card that
    // is not shown would keep a split from giving this window less (#78).
    minimumSize = java.awt.Dimension(0, 0)
    makePanel()
    center.add(message, MESSAGE)
    center.add(diffHolder, DIFF)
    center.add(picturesHolder, PICTURES)
    add(JPanel(BorderLayout()).apply {
      add(toolbar, BorderLayout.NORTH)
      add(labels, BorderLayout.SOUTH)
    }, BorderLayout.NORTH)
    add(JPanel(BorderLayout()).apply {
      add(center, BorderLayout.CENTER)
      add(commentUnder, BorderLayout.SOUTH)
    }, BorderLayout.CENTER)
    add(footer, BorderLayout.SOUTH)
    layoutPick.picked = layoutNow.ordinal
    labelCards.show(labels, layoutNow.name)
    clearDiff("")

    addHierarchyListener { event ->
      if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
        // The list of the scope is read for a diff tab that is on screen, also while Changes is hidden.
        controller.diffTabShown(threadId, isShowing)
        render()
      }
    }
    scope.launch {
      combine(controller.state, controller.right.changes) { _, _ -> }.collect { render() }
    }
    scope.launch {
      // The record of the thread is read off the UI thread: the store answers under a lock that reads of the disk hold.
      sessions.store.revision.collectLatest {
        val read = withContext(Dispatchers.IO) { sessions.store.get(threadId) }
        record = read
        recordRead = true
        render()
      }
    }
    scope.launch {
      // How many comments wait for the next message of this thread. Read from disk, off the UI thread.
      sessions.comments.revision.collectLatest {
        val ready = withContext(Dispatchers.IO) { runCatching { sessions.comments.pending(threadId).size }.getOrDefault(0) }
        chipFull = j3.review.readyText(ready).orEmpty()
        chipCount = ready.toString()
        chip.text = chipFull
        chip.isVisible = ready > 0
        footer.revalidate()
        footer.repaint()
      }
    }
    scope.launch {
      wanted.collectLatest { key ->
        if (key == null) return@collectLatest
        val place = beforePlace(key)
        val kept = beforeKept?.takeIf { it.first == place }
        // Interruptible: a file that the tab leaves stops the git command that reads for it.
        // A picture's two sides are drawn here too, off the UI thread.
        val read = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { loadDiff(key, kept != null, kept?.second).also { it.pictures?.drawn() } }
        if (read.problem == null) beforeKept = place to read.before
        show(read)
      }
    }
  }

  override fun dispose() {
    controller.diffTabShown(threadId, false)
    scope.cancel()
    panel?.let { Disposer.dispose(it) }
    panel = null
    viewer = null
    shown = null
    removeAll()
  }

  /** Where the focus goes when the tab comes to the front. */
  fun focusTarget(): JComponent? = panel?.preferredFocusedComponent ?: this

  /** A new panel of the platform for the layout that is picked. Its own toolbar is hidden: j3 draws the toolbar. */
  private fun makePanel() {
    panel?.let { Disposer.dispose(it) }
    viewer = null
    val made = DiffRequestPanelImpl(project, null, UserDataHolderBase().apply {
      putUserData(DiffUserDataKeysEx.FORCE_DIFF_TOOL, if (layoutNow == DiffLayout.UNIFIED) UnifiedDiffTool.INSTANCE else SimpleDiffTool.INSTANCE)
      putUserData(TextDiffSettings.KEY, settings)
      putUserData(J3_RIGHT_PANEL) { created -> viewerCreated(created) }
    })
    UIUtil.findComponentOfType(made.component, DiffHeaderToolbarPanel::class.java)?.parent?.isVisible = false
    panel = made
    diffHolder.removeAll()
    diffHolder.add(made.component, BorderLayout.CENTER)
    diffHolder.revalidate()
  }

  /** A line for whoever checks the tab without looking at it. */
  fun describe(): String =
    "title='${file.title}' position='${position.text}' whitespaceInBar=${fit.whitespace} scope='${scopeChoice.text}' layout=${layoutNow.label} whitespace=${whitespace.on} " +
    "labels=${if (layoutNow == DiffLayout.UNIFIED) "'${oneLabel.text}'" else "'${leftLabel.text}' | '${rightLabel.text}'"} viewed=${viewedBox.isSelected} " +
    "diff=${shown?.path} repo=${otherRepo ?: "own"} viewer=${viewer?.javaClass?.simpleName} platformToolbar=${platformToolbarShown()} message='${message.text}' " +
    "toolbar=[${describeToolbar()}] footer=[${describeFooter()}] status='${status.text}' " +
    "comment=${if (commentBox.isVisible) "'${commentTitle.text}' ${if (commentInlay != null) "in the editor" else "under the diff"} outline=${commentOutline != null} buttons=${describeCommentButtons()}" else "closed"}"

  /** The toolbar and the comment box in numbers: the width and height of the bar, what each of its parts wants, and the box. */
  fun describeSizes(): String {
    fun wants(panel: java.awt.Container) = panel.components.filter { it.isVisible }.map { it.preferredSize.width }
    val parts = toolbar.components.filterIsInstance<JPanel>()
    val overlaps = footer.components.filter { it.isVisible && it.width > 0 }.let { parts -> parts.any { a -> parts.any { b -> a !== b && a.bounds.intersects(b.bounds) } } }
    return "footer=${footer.width}x${footer.height} footerFit=$footerFit footerOverlaps=$overlaps tab=$width bar=${toolbar.width}x${toolbar.height} fit=$fit position='${position.text}' parts=${parts.map { wants(it) }} box=${commentCard.width}x${commentCard.height} " +
           "boxButtons=${UIUtil.findComponentsOfType(commentCard, OutlineButton::class.java).filter { it.isVisible }.map { "${it.text}@${it.x},${it.y}+${it.width}" }}"
  }

  /** How many colours the text of each side is drawn in, left to right: one is a text that no grammar coloured. */
  fun describeColours(): List<Int> = editors().map { textColours(it) }

  /** The buttons of the comment box that are drawn, each with its tooltip. */
  private fun describeCommentButtons(): List<String> = UIUtil.findComponentsOfType(commentCard, OutlineButton::class.java).filter { it.isVisible }.map { "${it.text} '${it.toolTipText}'" }

  /** The icon buttons that are drawn: the action of each without the prefix of its id, whether it can be pressed, and its tooltip. */
  fun describeToolbar(): String = buttons.filter { it.isVisible }.joinToString(", ") {
    "${it.id.removePrefix("j3.Changes.")} ${if (it.presentation.isEnabled) "on" else "off"} '${it.presentation.text}'"
  }

  /** The controls of the footer that are drawn, with what each says under the pointer. */
  fun describeFooter(): String = footer.components.filter { it.isVisible && it.width > 0 }.mapNotNull { part ->
    when (part) {
      is OutlineButton -> "${part.text} ${if (part.isEnabled) "on" else "off"} '${part.toolTipText}'"
      is JBLabel -> part.text.takeIf { it.isNotEmpty() }?.let { "'$it'" }
      else -> null
    }
  }.joinToString(", ")

  /** Whether the toolbar of the platform's own panel is on screen. j3 hides it. */
  private fun platformToolbarShown(): Boolean = panel?.let { UIUtil.findComponentOfType(it.component, DiffHeaderToolbarPanel::class.java)?.parent?.isVisible } == true

  private fun render() {
    val record = record
    val state = controller.state.value?.takeIf { it.threadId == threadId && !it.scratch }
    val choice = controller.right.choiceOf(threadId)
    val settled = record?.state == ThreadState.SETTLED
    // Before the record was read once nothing is said about the thread.
    if (recordRead && (record == null || settled)) {
      thread = null
      files = emptyList()
      change = null
      path = choice.selected
      file.shownPath = null
      wanted.value = null
      clearDiff(diffTabSentence(record != null, settled, path, read = false, problem = null, listed = false).orEmpty())
      fillControls(null, null)
      return
    }
    // The windows are about another thread just now: what this tab shows of its own thread stays as it is.
    if (state == null) return
    thread = state
    // A thread in a folder that only holds repositories has no list of its own: each file is of one of the repositories.
    val several = state.repoChanges
    val threadScope = if (several != null) ChangeScope.UNCOMMITTED else scopeShown(choice.scope, state.turnSnapshot, state.branchBase)
    val own = if (several != null) null else when (threadScope) {
      ChangeScope.SINCE_START -> state.sinceStart
      ChangeScope.THIS_TURN -> state.thisTurn
      ChangeScope.UNCOMMITTED -> state.uncommitted
      ChangeScope.BRANCH -> state.branchScope
    }
    val others = several ?: state.others
    path = choice.selected
    // The repository of the file: the thread's own, in the scope in front, or another one of the place, in Uncommitted.
    val source = diffSource(path, state.folder, threadScope, own, others)
    val elsewhere = source?.own == false
    val scopeNow = source?.scope ?: threadScope
    shownScope = scopeNow
    otherRepo = if (elsewhere) source?.root?.let { root -> state.repos.firstOrNull { it.root == root } }?.let { j3.repos.repoLabel(it, state.repos) } else null
    ownFiles = withoutShadowed(own, state.folder, others)?.takeIf { it.problem == null }?.files.orEmpty()
    otherReads = others
    files = rows().filterIsInstance<j3.ui.right.ChangeRow.File>().map { it.change }
    // Known by its path in the folder of the thread, whichever repository it is in.
    change = source?.change?.copy(path = path ?: source.change.path)
    file.shownPath = path
    // The lists that were looked at are read: the thread's own, or those of the other repositories when it has none.
    val read = if (several != null) several.all { it.changes != null || it.notRead } else own != null || elsewhere
    val sentence = diffTabSentence(true, false, path, read = read, problem = own?.problem.takeIf { !elsewhere }, listed = change != null)
    val found = change
    val base = source?.base
    if (sentence != null || found == null || base == null || source == null) {
      wanted.value = null
      // While the list is read again, the diff of the same file in the same scope stays; anything else takes it off the screen.
      val on = shown
      if (!(sentence == "" && diffStays(on?.path, on?.scope, on?.base, path, scopeNow, null, on?.root, source?.root))) clearDiff(sentence.orEmpty())
    }
    else {
      // Another file, scope or commit was chosen: the diff of before goes at once, and is not seen under the new labels.
      val on = shown
      if (on != null && !diffStays(on.path, on.scope, on.base, path, scopeNow, base, on.root, source.root)) clearDiff("")
      // A hidden tab reads no file: the diff is read when the tab is back on screen.
      wanted.value = if (isShowing) DiffKey(threadId, state.folder, base, found, state.folderReads, scopeNow, root = source.root, rel = source.change.path) else null
    }
    fillControls(state, source?.base)
  }

  /** Fills the toolbar, the labels and the footer for what the tab shows now. */
  private fun fillControls(state: ThreadPanelState?, baseId: String?) {
    filling = true
    try {
      val found = change
      project.service<DiffTabs>().retitle(file, diffTabTitle(shownScope, path))
      scopeChoice.text = scopeLabel(shownScope, state?.branchBase)
      // A file of another repository is compared with the last commit there, and in no other scope.
      scopeChoice.isEnabled = state != null && otherRepo == null && state.repoChanges == null
      scopeChoice.toolTipText = when {
        otherRepo != null -> "This file is in $otherRepo: what is uncommitted there is shown"
        state?.repoChanges != null -> j3.ui.right.ONE_REPOSITORY_SCOPES
        else -> "Which changes are compared"
      }
      scopeChoice.isVisible = state != null
      viewedBox.isVisible = found != null
      viewedBox.isSelected = found != null && state != null && found.path in state.viewed
      val both = if (found == null || state == null) "" to ""
      // The branch and the commit of the thread are those of its own repository: a file of another one has neither here.
      else if (otherRepo != null || state.repoChanges != null) revisionLabels(shownScope, found.kind, null, baseId, null, null, uncommitted = true)
      else revisionLabels(shownScope, found.kind, state.branchBase, baseId, state.branch ?: state.headBranch, state.head, uncommitted = !found.committed)
      leftLabel.text = both.first
      rightLabel.text = both.second
      oneLabel.text = if (found == null) "" else unifiedLabel(both)
      labels.isVisible = found != null
      askButton.isVisible = found != null
      // A thread that takes no message has no Send now: it is settled, or its agent is gone.
      sendNowButton.isVisible = takesMessage()
      val next = nextFile(rows(), path, forward = true)
      nextFileButton.isEnabled = next != null
      nextFileButton.isVisible = state != null
      val key = changesShortcuts(listOf(NEXT_FILE))[NEXT_FILE]
      nextKey = key
      nextFull = listOfNotNull(NEXT_NO_KEY, key).joinToString(" ")
      nextTip = when {
        next != null -> "Next changed file" + (key?.let { " ($it)" } ?: "")
        else -> "Next file: this is the last changed file"
      }
      nextFileButton.text = nextFull
      nextFileButton.toolTipText = nextTip
      footer.revalidate()
    }
    finally {
      filling = false
    }
    shortcuts = changesShortcuts(CHANGES_ACTION_IDS)
    refreshToolbar()
    revalidate()
    repaint()
  }

  /** The rows of Changes with every group open: the order of the files. */
  private fun rows(): List<j3.ui.right.ChangeRow> {
    val state = thread ?: return emptyList()
    val beside = if (otherReads.isEmpty()) emptyList() else j3.ui.right.repoRows(otherReads, state.repos, state.folder, changesGrouped(), emptySet(), emptySet(), emptySet())
    return changeTree(ownFiles, changesGrouped(), emptySet(), emptySet()) + beside
  }

  private fun show(read: LoadedDiff) {
    val key = read.key
    // Asked for by a file that the tab has left since.
    if (wanted.value != key) return
    if (read.problem != null) {
      clearDiff(read.problem)
      return
    }
    read.pictures?.let { pair ->
      closeComment()
      if (shown != null) panel?.setRequest(null)
      shown = null
      loaded = read
      viewer = null
      picturesHolder.removeAll()
      picturesHolder.add(beforeAfter(pair, key.change.path.substringAfterLast('/')), BorderLayout.CENTER)
      cards.show(center, PICTURES)
      refreshToolbar()
      revalidate()
      repaint()
      return
    }
    val current = shown
    // The same two texts of the same comparison: the diff stays as it is, with its scroll position and its selection.
    if (current != null && current.threadId == key.threadId && current.path == key.change.path && current.scope == key.scope && current.base == key.base && current.root == key.root &&
        current.before == read.before && current.after == read.after) {
      // The same text, read again: the file may be another one under its name by now, and the record follows it.
      nowDocument?.let { document -> j3.ui.files.LoadedFrom.shared.run { loaded(document, loading(document), read.afterFrom) } }
      return
    }
    closeComment()
    shown = ShownDiff(key.threadId, key.workDir, key.change.path, read.before, read.after, key.scope, key.base, key.root)
    loaded = read
    request(read)
  }

  /** The document of the side that shows the file as it is now, of the diff that is shown. */
  private var nowDocument: com.intellij.openapi.editor.Document? = null

  /** Gives the two texts of [read] to the panel of the platform. */
  private fun request(read: LoadedDiff) {
    val key = read.key
    val contents = DiffContentFactory.getInstance()
    val absolute = Path.of(key.workDir, key.change.path).form()
    // A file of that name and no content stands for the type: a grammar is found by the name of a file, and the
    // type that the name alone gives is unknown for every language the platform colours by grammar.
    // Each side by its own first line: a script whose shebang changed is coloured as it was on each side.
    fun named(text: String, other: String) = highlightFile(j3.ui.chat.colourName(key.change.path, j3.ui.chat.firstLineOf(text.ifEmpty { other })))
    fun side(text: String, other: String) = contents.create(project, text, named(text, other)).also {
      it.document.putUserData(J3_DIFF_PATH, absolute)
      it.document.putUserData(J3_DIFF_THREAD, key.threadId)
    }
    viewer = null
    // No titles, and no row for them: j3 draws the label over each side itself.
    // The side that shows the file as it is now: what is selected there can go with the next message.
    val request = SimpleDiffRequest(key.change.path, side(read.before, read.after), side(read.after, read.before).also {
      it.document.putUserData(j3.ui.files.J3_DIFF_NOW, true)
      nowDocument = it.document
      // The text of this side was read from that file: what is selected gives its text only while the file is that one.
      j3.ui.files.LoadedFrom.shared.run { loaded(it.document, loading(it.document), read.afterFrom) }
    }, null, null)
    request.putUserData(DiffUserDataKeysEx.EDITORS_HIDE_TITLE, true)
    panel?.setRequest(request)
    cards.show(center, DIFF)
    refreshToolbar()
  }

  /** Takes the diff off the screen and says [text] in its place. */
  private fun clearDiff(text: String) {
    closeComment()
    if (shown != null) panel?.setRequest(null)
    shown = null
    loaded = null
    viewer = null
    message.text = text
    cards.show(center, MESSAGE)
    refreshToolbar()
  }

  private fun viewerCreated(created: FrameDiffTool.DiffViewer) {
    // A box that stood in the editor of the viewer before went with that editor: it is closed, not left behind unseen.
    if (commenting != null) closeComment()
    val made = created as? DiffViewerBase
    viewer = made?.takeIf { it is UnifiedDiffViewer || it is SimpleDiffViewer }
    // What the buttons can do follows the selection, the caret and the changes the viewer has found.
    for (editor in editors()) {
      editor.selectionModel.addSelectionListener(object : SelectionListener {
        override fun selectionChanged(e: SelectionEvent) = refreshToolbar()
      })
      editor.caretModel.addCaretListener(object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) = refreshToolbar()
      })
    }
    made?.addListener(object : DiffViewerListener() {
      override fun onAfterRediff() = refreshToolbar()
    })
    refreshToolbar()
  }

  /** The viewer of the diff that is on screen, or null. */
  private fun liveViewer(): DiffViewerBase? = viewer?.takeIf { !it.isDisposed && shown != null }

  private fun editors(): List<Editor> = when (val now = viewer?.takeIf { !it.isDisposed }) {
    is UnifiedDiffViewer -> listOf(now.editor)
    is SimpleDiffViewer -> now.editors
    else -> emptyList()
  }

  private fun steps(): PrevNextDifferenceIterable? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> now.differenceIterable
    is SimpleDiffViewer -> now.differenceIterable
    else -> null
  }

  private fun textSettings(): TextDiffSettings? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> now.textSettings
    is SimpleDiffViewer -> now.textSettings
    else -> null
  }

  /** The change the caret stands at and how many there are, counted in the side the caret is in. */
  private fun changePlace(): Pair<Int?, Int> = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> {
      val starts = now.diffChanges.orEmpty().filter { !it.isSkipped }.map { it.line1 }
      changeAt(starts, now.editor.caretModel.logicalPosition.line) to starts.size
    }
    is SimpleDiffViewer -> {
      val side = now.currentSide
      val starts = now.diffChanges.filter { !it.isSkipped }.map { it.getStartLine(side) }
      changeAt(starts, now.getEditor(side).caretModel.logicalPosition.line) to starts.size
    }
    else -> null to 0
  }

  /** What the six buttons depend on, as it is now. */
  private fun actionsState(): ChangesActionsState {
    val live = liveViewer()
    val iterable = steps()
    return ChangesActionsState(
      thread = thread != null, selected = path?.takeIf { change != null }, deleted = change?.kind == ChangeKind.DELETED,
      diff = live != null, lines = commenting ?: selectedLines(), commenting = commenting != null,
      previous = iterable?.canGoPrev() == true, next = iterable?.canGoNext() == true, collapsed = textSettings()?.isExpandByDefault == false,
    )
  }

  /** The button of the action [id] as it would be drawn now. Null when it is not drawn. */
  fun actionView(id: String): ActionView? = changesActions(actionsState(), shortcuts).firstOrNull { it.id == id }

  /** Whether [focused] is where the user types a comment. */
  fun isTyping(focused: Component?): Boolean = focused != null && SwingUtilities.isDescendingFrom(focused, commentBox)

  /** Does what the action [id] does. The caller has checked that it can run. */
  fun perform(id: String) {
    when (id) {
      CHANGES_PREVIOUS -> steps()?.takeIf { it.canGoPrev() }?.goPrev()
      CHANGES_NEXT -> steps()?.takeIf { it.canGoNext() }?.goNext()
      CHANGES_COMMENT -> openComment(selectedLines())
      CHANGES_OPEN -> openFile()
      CHANGES_COLLAPSE -> textSettings()?.let { text ->
        // As the platform's own button does it: the choice is kept for the next diff, and this diff follows it now.
        val expand = !text.isExpandByDefault
        text.isExpandByDefault = expand
        when (val now = liveViewer()) {
          is UnifiedDiffViewer -> now.foldingModel.expandAll(expand)
          is SimpleDiffViewer -> now.foldingModel.expandAll(expand)
          else -> {}
        }
      }
      CHANGES_OPTIONS -> showOptions()
    }
    refreshToolbar()
  }

  /** The platform's menu of how the diff is compared and drawn, under its button. */
  private fun showOptions() {
    val live = liveViewer() ?: return
    val editor = editors().firstOrNull() ?: return
    // The menu of the viewer itself where it gives one; else the menus that the hidden toolbar of the panel holds.
    val platform = (live as? UnifiedDiffViewer)?.createRightToolbarActions()?.filterIsInstance<ActionGroup>()?.firstOrNull() ?: hiddenMenus()
    // A toolbar with no room for `Ignore whitespace` has it here, first.
    val own = if (fit.whitespace) null else object : DumbAwareToggleAction("Ignore Whitespace", "Hide whitespace-only changes", null) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = settings.ignorePolicy == IgnorePolicy.IGNORE_WHITESPACES
      override fun setSelected(e: AnActionEvent, state: Boolean) = ignoreWhitespace(state)
    }
    val group = when {
      own == null -> platform ?: return
      platform == null -> DefaultActionGroup(own)
      else -> DefaultActionGroup(own, com.intellij.openapi.actionSystem.Separator.getInstance(), platform)
    }
    val context = DataManager.getInstance().getDataContext(editor.contentComponent)
    val popup = j3.ui.selectPopup(null, group, context, showDisabled = true, multi = true)
    buttons.firstOrNull { it.id == CHANGES_OPTIONS && it.isShowing }?.let { popup.showUnderneathOf(it) } ?: popup.showInCenterOf(this)
  }

  /** The menus among the actions of the platform's hidden toolbar, as one menu; null when it holds none. */
  private fun hiddenMenus(): ActionGroup? {
    val header = panel?.let { UIUtil.findComponentOfType(it.component, DiffHeaderToolbarPanel::class.java) } ?: return null
    val menus = UIUtil.findComponentsOfType(header, com.intellij.openapi.actionSystem.impl.ActionToolbarImpl::class.java)
      .flatMap { bar -> (bar.actionGroup as? DefaultActionGroup)?.childActionsOrStubs?.toList().orEmpty() }
      .filterIsInstance<ActionGroup>().filter { it.templatePresentation.isPopupGroup }
    return if (menus.isEmpty()) null else DefaultActionGroup(menus.flatMap { (it as? DefaultActionGroup)?.childActionsOrStubs?.toList() ?: listOf(it) })
  }

  private fun refreshToolbar() {
    val views = changesActions(actionsState(), shortcuts)
    for (button in buttons) {
      val view = views.firstOrNull { it.id == button.id }
      button.isVisible = view != null
      view?.let { button.show(it) }
    }
    val (at, count) = changePlace()
    val number = fileNumber(rows(), path)
    positionWords = positionText(at, count, number, files.size)
    positionNumbers = positionShort(at, count, number, files.size)
    val picked = if (commenting == null) selectedLines() else null
    commentButton.isVisible = picked != null
    if (picked != null) {
      commentButton.text = commentTitleOf(picked)
      commentButton.toolTipText = "Leave a note for the agent on these lines" + (commentKey()?.let { " ($it)" } ?: "")
    }
    val live = liveViewer() != null
    layoutPick.isEnabled = thread != null
    whitespace.isEnabled = live
    whitespace.on = settings.ignorePolicy == IgnorePolicy.IGNORE_WHITESPACES
    fitToolbar()
  }

  /** Lays the two sides out as [picked] says, for this tab and for the tabs opened after it. */
  fun pickLayout(picked: DiffLayout) {
    if (picked == layoutNow) return
    layoutNow = picked
    PropertiesComponent.getInstance().setValue(LAYOUT_KEY, picked.name)
    layoutPick.picked = picked.ordinal
    labelCards.show(labels, picked.name)
    closeComment()
    makePanel()
    loaded?.let { request(it) }
    refreshToolbar()
  }

  /** Leaves the changes of spaces alone out of the diff, or shows them again. For this tab only. */
  fun ignoreWhitespace(ignore: Boolean) {
    settings.ignorePolicy = if (ignore) IgnorePolicy.IGNORE_WHITESPACES else IgnorePolicy.DEFAULT
    refreshToolbar()
  }

  /** The scopes of the thread, under the choice of the toolbar. The pick is the pick of Changes: both follow it. */
  private fun showScopes(under: JComponent) {
    val state = thread ?: return
    val group = DefaultActionGroup()
    for (offered in j3.ui.right.scopesIn(state.folder, state.repos, state.turnSnapshot, state.branchBase)) group.add(object : DumbAwareToggleAction(scopeLabel(offered, state.branchBase)) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = shownScope == offered
      override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (state) pickScope(offered)
      }
    })
    val context = DataManager.getInstance().getDataContext(under)
    j3.ui.selectPopup(null, group, context).showUnderneathOf(under)
  }

  fun pickScope(picked: ChangeScope) {
    controller.right.choose(threadId) { it.copy(scope = picked, notice = null) }
    // The other scope may not be read yet.
    controller.refresh()
  }

  /** Whether there is a changed file after the one that is shown, or before it. */
  fun hasFile(forward: Boolean): Boolean = thread != null && nextFile(rows(), path, forward) != null

  /** Shows the changed file after the one that is shown, or the one before it. Its group in Changes is opened. */
  fun goToFile(forward: Boolean) {
    val next = nextFile(rows(), path, forward) ?: return
    controller.right.choose(threadId) { it.copy(selected = next, notice = null, collapsed = groupOf(next)?.let { group -> it.collapsed - group } ?: it.collapsed) }
  }

  /** The lines of the file that are selected in the diff, or null. */
  private fun selectedLines(): CommentLines? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> {
      val selection = now.editor.selectionModel
      if (!selection.hasSelection()) null
      else {
        val (first, last) = selectedRows(now.editor)
        commentLines((first..last).map { line -> now.transferLineFromOnesideStrict(Side.LEFT, line) to now.transferLineFromOnesideStrict(Side.RIGHT, line) })
      }
    }
    is SimpleDiffViewer -> {
      // The side the caret is in first: a selection left behind in the other side is not what the user looks at.
      val side = listOf(now.currentSide, now.currentSide.other()).firstOrNull { now.getEditor(it).selectionModel.hasSelection() }
      side?.let { selectedRows(now.getEditor(it)).let { (first, last) -> CommentLines(it == Side.RIGHT, first, last) } }
    }
    else -> null
  }

  /** The first and the last line of the selection of [editor]. A selection that ends at the start of a line does not include that line. */
  private fun selectedRows(editor: Editor): Pair<Int, Int> {
    val selection = editor.selectionModel
    val document = editor.document
    val first = document.getLineNumber(selection.selectionStart)
    var last = document.getLineNumber(selection.selectionEnd)
    if (last > first && selection.selectionEnd == document.getLineStartOffset(last)) last--
    return first to last
  }

  /** The lines of the file that the caret stands in, where nothing is selected. */
  private fun caretLines(): CommentLines? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> now.editor.caretModel.logicalPosition.line.let { line ->
      commentLines(listOf(now.transferLineFromOnesideStrict(Side.LEFT, line) to now.transferLineFromOnesideStrict(Side.RIGHT, line)))
    }
    is SimpleDiffViewer -> now.currentSide.let { side -> now.getEditor(side).caretModel.logicalPosition.line.let { CommentLines(side == Side.RIGHT, it, it) } }
    else -> null
  }

  /** The editor that shows [lines], and the last of its own lines that the comment is about. */
  private fun editorOf(lines: CommentLines): Pair<Editor, IntRange>? = when (val now = liveViewer()) {
    is UnifiedDiffViewer -> {
      val side = if (lines.now) Side.RIGHT else Side.LEFT
      val first = now.transferLineToOnesideStrict(side, lines.first)
      val last = now.transferLineToOnesideStrict(side, lines.last)
      if (first < 0 || last < first) null else now.editor to (first..last)
    }
    is SimpleDiffViewer -> now.getEditor(if (lines.now) Side.RIGHT else Side.LEFT) to (lines.first..lines.last)
    else -> null
  }

  private fun commentTitleOf(lines: CommentLines): String = commentRange(lines.first + 1, lines.last + 1) + if (lines.now) "" else " (as it was)"

  /** The key of "Comment for Agent…", which opens the box in a diff tab. */
  private fun commentKey(): String? = changesShortcuts(listOf(COMMENT_FOR_AGENT))[COMMENT_FOR_AGENT]

  /** Whether the thread of this tab takes a message now: it is there, not settled, and its agent is known. */
  private fun takesMessage(): Boolean {
    val known = record ?: return false
    return known.state != ThreadState.SETTLED && j3.agents.AgentDefinitions.byId(known.agentId) != null
  }

  /** For the key of "Comment for Agent…": the box for the lines that are selected, or for the line the caret is in. */
  fun commentFromKey() {
    if (commenting != null) commentText.requestFocusInWindow() else openComment(selectedLines() ?: caretLines())
  }

  /** For the dev commands: selects the lines [first] to [last] of the side as it is now, counted from 0, and opens the box with [text] typed. */
  fun commentOn(first: Int, last: Int, text: String) {
    val editor: Editor? = when (val now = liveViewer()) {
      is UnifiedDiffViewer -> now.editor
      is SimpleDiffViewer -> now.getEditor(Side.RIGHT)
      else -> null
    }
    editor?.let {
      val lines = it.document.lineCount
      if (lines > 0) it.selectionModel.setSelection(it.document.getLineStartOffset(first.coerceIn(0, lines - 1)), it.document.getLineEndOffset(last.coerceIn(0, lines - 1)))
    }
    refreshToolbar()
    openComment(selectedLines())
    commentText.text = text
  }

  /** For the dev commands: presses `Add to message` or `Send now` of the open box. */
  fun pressComment(sendNow: Boolean) = addComment(sendNow)

  /** For the dev commands: presses `Ask about this file`. */
  fun pressAsk() = askAboutFile()

  /**
   * Opens the box for [lines]: in the editor, under the last of the lines, on the side they are in. The lines keep
   * an accent outline while the box is open. Where the editor cannot hold the box it stands directly under the diff.
   */
  private fun openComment(lines: CommentLines?) {
    if (lines == null || shown == null) return
    closeComment()
    commenting = lines
    commentTitle.text = commentTitleOf(lines)
    commentText.text = ""
    status.text = ""
    sendNowButton.isVisible = takesMessage()
    commentBox.isVisible = true
    val place = editorOf(lines)
    val inlay = place?.let { (editor, rows) -> inEditor(editor, rows) }
    commentInlay = inlay
    if (inlay == null) {
      commentUnder.add(commentBox, BorderLayout.CENTER)
      commentUnder.revalidate()
    }
    refreshToolbar()
    revalidate()
    // Sized once the box has its width: the event of its resize comes after the first drawing.
    SwingUtilities.invokeLater { if (commentBox.isVisible) fitCommentRow(commentCard.width) }
    commentText.requestFocusInWindow()
  }

  /** Puts the box into [editor] under the last of [rows] and outlines the rows. Null when the editor does not take it. */
  private fun inEditor(editor: Editor, rows: IntRange): com.intellij.openapi.editor.Inlay<*>? {
    // Taken as a plain editor has them: the types of the editor of a diff are not all in reach of a plugin.
    val document = editor.document
    val markup = editor.markupModel
    val host = editor as? com.intellij.openapi.editor.ex.EditorEx ?: return null
    if (rows.last >= document.lineCount) return null
    return try {
      val properties = com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager.Properties(
        com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager.ResizePolicy.none(), null, true, false, true, true, 0, document.getLineEndOffset(rows.last),
      )
      val inlay = com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager.getInstance().addComponent(host, commentBox, properties) ?: return null
      val outline = markup.addRangeHighlighter(
        document.getLineStartOffset(rows.first), document.getLineEndOffset(rows.last), com.intellij.openapi.editor.markup.HighlighterLayer.SELECTION - 1, null,
        com.intellij.openapi.editor.markup.HighlighterTargetArea.LINES_IN_RANGE,
      )
      outline.customRenderer = com.intellij.openapi.editor.markup.CustomHighlighterRenderer { drawn, highlighter, g ->
        // One thin accent line around each of the lines, as the board draws it.
        g.color = KitSwing.color(KitColor.Accent)
        val width = drawn.contentComponent.width
        val first = drawn.document.getLineNumber(highlighter.startOffset)
        val last = drawn.document.getLineNumber(highlighter.endOffset)
        for (line in first..last) g.drawRect(0, drawn.logicalPositionToXY(com.intellij.openapi.editor.LogicalPosition(line, 0)).y, width - 1, drawn.lineHeight - 1)
      }
      commentOutline = editor to outline
      inlay
    }
    catch (e: com.intellij.openapi.progress.ProcessCanceledException) {
      throw e
    }
    catch (_: Exception) {
      null
    }
  }

  private fun closeComment() {
    if (commenting == null && !commentBox.isVisible) return
    commenting = null
    commentText.text = ""
    commentBox.isVisible = false
    commentInlay?.let { runCatching { com.intellij.openapi.util.Disposer.dispose(it) } }
    commentInlay = null
    commentOutline?.let { (editor, outline) -> if (!editor.isDisposed) runCatching { editor.markupModel.removeHighlighter(outline) } }
    commentOutline = null
    commentBox.parent?.remove(commentBox)
    commentUnder.removeAll()
    commentUnder.revalidate()
    refreshToolbar()
    revalidate()
  }

  /**
   * Adds the comment to the thread of this tab. It goes out with the next message. With [sendNow] it goes to the
   * agent at once, alone: the other comments that wait and what is typed in the box of the thread stay as they are.
   * While a turn runs it waits behind the turn, as a message from the box does.
   */
  private fun addComment(sendNow: Boolean) {
    val lines = commenting ?: return
    val on = shown ?: return
    val text = commentText.text.trim()
    if (text.isEmpty()) return
    val target = commentTarget(
      filePath = null, taggedPath = Path.of(on.workDir, on.path).form(), workDir = on.workDir,
      startLine = lines.first, endLine = lines.last, endColumn = 1, hasSelection = true, documentText = if (lines.now) on.after else on.before,
    )
    closeComment()
    if (target == null) {
      status.text = "These lines cannot be commented."
      return
    }
    // Not in the scope of this tab: the tab may be closed before the comment is on disk, and the click must not be lost.
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    val saving = kotlinx.coroutines.GlobalScope.async(Dispatchers.IO) {
      j3.review.saveComment(
        sessions.comments, on.threadId, target, text, sendNow,
        // Asked of the store here, off the UI thread: the thread may have been settled or deleted while the box was open.
        takes = { sessions.store.get(on.threadId).let { it != null && it.state != ThreadState.SETTLED && j3.agents.AgentDefinitions.byId(it.agentId) != null } },
        session = { sessions.get(on.threadId) },
      )
    }
    scope.launch { status.text = saving.await() }
  }

  /**
   * Brings the tab of the thread to the front and puts the path of the file into its box, at the caret, as the
   * Files window does for a file. The caret is left in the box. Nothing is sent.
   */
  private fun askAboutFile() {
    val asked = path?.takeIf { change != null } ?: return
    // Left for the box first: the box of a tab that is not on screen is drawn only when the tab is in front.
    j3.ui.chat.ComposerRequests.insertWhenShown(threadId, j3.ui.chat.mention(asked))
    project.service<j3.ui.ThreadsController>().actions.open(threadId)
  }

  /** Opens the file that is shown itself in the editor area, to be read as every file is: `Edit File` there makes it writable. */
  private fun openFile() {
    val now = thread ?: return
    val asked = path ?: return
    scope.launch {
      val opened = openInEditor(project, now.folder, asked, owner = j3.ui.files.Owner(now.threadId, now.projectPath, now.folder))
      if (!opened) status.text = "$asked cannot be opened: it is gone, or it is not inside the thread's folder."
    }
  }

  private companion object {
    const val MESSAGE = "message"
    const val DIFF = "diff"
    const val PICTURES = "pictures"
    const val LAYOUT_KEY = "j3.diff.layout"
    const val COMMENT_FOR_AGENT = "j3.CommentForAgent"
  }
}

/** The action that goes to the next changed file from a diff tab. */
private const val ASK_FULL = "Ask about this file"
private const val ASK_SHORT = "Ask"
private const val NEXT_NO_KEY = "Next file"

internal const val NEXT_FILE = "j3.Diff.NextFile"
internal const val PREVIOUS_FILE = "j3.Diff.PreviousFile"

/** Fills [component] with a rounded [ground] and draws a rounded [line] around it, as the cards of the boards are drawn. */
private fun rounded(g: java.awt.Graphics, component: JComponent, ground: java.awt.Color?, line: java.awt.Color?, radius: Int, focused: Boolean = false) {
  val g2 = g.create() as java.awt.Graphics2D
  try {
    g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    val arc = JBUI.scale(radius) * 2
    if (ground != null) {
      g2.color = ground
      g2.fillRoundRect(0, 0, component.width - 1, component.height - 1, arc, arc)
    }
    if (line != null) {
      g2.color = line
      val stroke = if (focused) KitSwing.space(j3.ui.kit.FOCUS_RING).toFloat() else 1f
      g2.stroke = java.awt.BasicStroke(stroke)
      g2.draw(java.awt.geom.RoundRectangle2D.Float(stroke / 2, stroke / 2, component.width - stroke, component.height - stroke, arc.toFloat(), arc.toFloat()))
    }
  }
  finally {
    g2.dispose()
  }
}

/**
 * A file with the name [name] and no content, for the platform to tell the type of a text by. The type that a name
 * alone gives is unknown for a language that is coloured by a grammar: such a type is told from a file.
 */
internal fun highlightFile(name: String): com.intellij.openapi.vfs.VirtualFile = com.intellij.testFramework.LightVirtualFile(name)

/** How many colours the highlighter of [editor] draws its text in. */
internal fun textColours(editor: Editor): Int = coloursOf((editor as? com.intellij.openapi.editor.ex.EditorEx)?.highlighter)

/** How many colours [highlighter] draws its text in; 0 for none. */
internal fun coloursOf(highlighter: com.intellij.openapi.editor.highlighter.EditorHighlighter?): Int {
  if (highlighter == null) return 0
  val colours = HashSet<java.awt.Color?>()
  val iterator = highlighter.createIterator(0)
  while (!iterator.atEnd()) {
    colours += iterator.textAttributes.foregroundColor
    iterator.advance()
  }
  return colours.size
}

/** Before and After of a changed picture, side by side, each with its words over it and its size line under it. */
internal fun beforeAfter(pair: PicturePair, name: String): JComponent = JPanel(GridLayout(1, 2, KitSwing.space(KitSpace.s3), 0)).apply {
  isOpaque = false
  border = JBUI.Borders.empty(KitSpace.s2)
  for ((words, side) in listOf("Before" to Triple(pair.beforeThere, pair.before, pair.beforeShown), "After" to Triple(pair.afterThere, pair.after, pair.afterShown))) {
    val (there, bytes, shown) = side
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(JBLabel(words).apply { foreground = KitSwing.color(KitColor.InkMuted); border = JBUI.Borders.compound(JBUI.Borders.emptyLeft(KitSpace.s0_5), JBUI.Borders.emptyBottom(KitSpace.s1)) }, BorderLayout.NORTH)
      // Not there is said apart from there but not read: a picture past the cap is not a removed one.
      val content = when {
        !there -> j3.ui.files.PicturePane(null, if (words == "Before") "Not there before" else "Removed")
        else -> j3.ui.files.PictureTabPanel(shown, j3.ui.files.pictureMissing(name, bytes != null))
      }
      add(content, BorderLayout.CENTER)
    })
  }
}
