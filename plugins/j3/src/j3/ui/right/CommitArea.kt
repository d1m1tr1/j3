package j3.ui.right

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import j3.ui.J3Colors
import j3.ui.diff.OutlineButton
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.Box
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/** What the commit area asks of the window around it. */
internal class CommitAreaActions(
  /** The user pressed `Commit`, or `Commit and Push…` when [andPush] is true. */
  val commit: (andPush: Boolean) -> Unit,
  /** The user pressed Stop while a commit runs. */
  val stop: () -> Unit,
  /** The user typed in the message box, or ticked or unticked Amend. */
  val drafted: (CommitDraft) -> Unit,
  /** The user pressed ⋮: the menu opens under [under]. */
  val more: (under: JComponent) -> Unit,
  /** The user chose the repository to commit in, by its root. */
  val pickRepository: (root: String) -> Unit = {},
  /** The user pressed `Generate`: the thread's agent is asked once for a message. */
  val generate: () -> Unit = {},
  /** The user pressed `Use it` on a generated message offered beside the box: it takes the box's place. */
  val useGenerated: () -> Unit = {},
  /** The user pressed `Dismiss` on a generated message offered beside the box. */
  val dismissGenerated: () -> Unit = {},
)

/**
 * An action with a key that holds only while the focus is inside one window of j3. The key is registered on the
 * component of that window, and the keymap keeps the key for its own action everywhere else.
 */
internal abstract class WindowKeyAction : DumbAwareAction()

/**
 * The commit area at the bottom of Changes, as board 1 draws it: the label `Commit message`, a box of three rows,
 * `Amend`, the buttons `Commit` and `Commit and Push…`, and ⋮ at the right. Under them one line says where the
 * commit is. The area only draws: what it shows comes from [show], and what the user does goes to [actions].
 * Made and used on the UI thread.
 */
internal class CommitArea(private val actions: CommitAreaActions) : JPanel(VerticalLayout(JBUI.scale(8))) {
  private val label = JBLabel("Commit message").apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() }

  /** `Commit in: backend`, in a place of several repositories: a choice when there is more than one to commit in. */
  private val repository = j3.ui.windows.HeaderChoice { under -> chooseRepository(under) }.apply { toolTipText = "The one repository that Commit acts on" }
  private val repositoryWords = JBLabel().apply { foreground = J3Colors.soft; font = JBUI.Fonts.smallFont() }

  /** What to commit first: a submodule of the repository has changes of its own. */
  private val before = plainText().apply { font = JBUI.Fonts.smallFont(); foreground = J3Colors.dim }
  private val repositoryRow = JPanel(VerticalLayout(JBUI.scale(4))).apply {
    isOpaque = false
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(repository); add(repositoryWords) })
    add(before)
    isVisible = false
  }

  private fun chooseRepository(under: JComponent) {
    val offered = state?.repositories.orEmpty()
    if (offered.isEmpty()) return
    val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
    for ((root, name) in offered) group.add(object : DumbAwareAction(name) {
      override fun actionPerformed(e: AnActionEvent) = actions.pickRepository(root)
    })
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(under)
    j3.ui.selectPopup(null, group, context).showUnderneathOf(under)
  }
  /** `Generate` at the right of the label, as the board `Generate` draws it. */
  private val generateButton = OutlineButton("Generate", small = true).apply { border = JBUI.Borders.empty(2, 10); addActionListener { actions.generate() } }

  /** The line under the box while Generate runs, or why it gave no message. */
  private val generateLine = plainText().apply { font = JBUI.Fonts.smallFont(); isVisible = false }

  /** A generated message offered beside what the user typed: `Generated`, the text, `Use it` and `Dismiss`, in a dashed frame. */
  private val offeredText = plainText()
  private val offer = JPanel(VerticalLayout(JBUI.scale(6))).apply {
    isOpaque = false
    border = javax.swing.BorderFactory.createCompoundBorder(
      javax.swing.BorderFactory.createDashedBorder(J3Colors.line, 1f, 4f, 3f, true), JBUI.Borders.empty(6, 8),
    )
    add(JBLabel("Generated").apply { foreground = J3Colors.dim; font = JBUI.Fonts.smallFont() })
    add(offeredText)
    add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
      isOpaque = false
      add(OutlineButton("Use it", small = true).apply { border = JBUI.Borders.empty(2, 10); addActionListener { actions.useGenerated() } })
      add(Box.createHorizontalStrut(JBUI.scale(8)))
      add(OutlineButton("Dismiss", small = true).apply { border = JBUI.Borders.empty(2, 10); addActionListener { actions.dismissGenerated() } })
    })
    isVisible = false
  }

  private val message = JBTextArea().apply {
    lineWrap = true
    wrapStyleWord = true
    font = UIUtil.getLabelFont()
    background = J3Colors.window
    // The room around the text is of the box, not of the text: a line never shows in it.
    border = JBUI.Borders.empty()
    accessibleContext.accessibleName = "Commit message"
  }

  /** The height of one row of the message. */
  private fun rowHeight(): Int = message.getFontMetrics(message.font).height

  /** Shows whole rows only: three, more with the text, eight at most ([messageRows]). A longer text scrolls. */
  private val messageScroll = object : JBScrollPane(message) {
    init {
      border = JBUI.Borders.empty()
      isOpaque = false
      viewport.isOpaque = false
      horizontalScrollBarPolicy = HORIZONTAL_SCROLLBAR_NEVER
    }

    override fun getPreferredSize(): java.awt.Dimension {
      val row = rowHeight()
      val lines = (message.preferredSize.height + row - 1) / row
      return java.awt.Dimension(super.getPreferredSize().width, messageRows(lines) * row)
    }
  }
  private val amend = JBCheckBox("Amend").apply {
    isOpaque = false
    font = JBUI.Fonts.smallFont()
    foreground = J3Colors.soft
    toolTipText = "Change the last commit of this thread instead of making a new one"
    addActionListener { if (!filling) actions.drafted(CommitDraft(message.text, isSelected)) }
  }
  private val commitButton = OutlineButton("Commit", main = true).apply { border = JBUI.Borders.empty(4, 12); addActionListener { actions.commit(false) } }
  private val pushButton = OutlineButton("Commit and Push…").apply { border = JBUI.Borders.empty(4, 12); addActionListener { actions.commit(true) } }
  private val moreAction = object : DumbAwareAction("More commit options", null, AllIcons.Actions.More) {
    override fun actionPerformed(e: AnActionEvent) = actions.more(moreButton)
  }
  private val moreButton: ActionButton = ActionButton(moreAction, moreAction.templatePresentation.clone(), "j3.Changes.Commit", ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE)
  private val note = plainText().apply { font = JBUI.Fonts.smallFont() }
  private val stop = ActionLink("Stop") { actions.stop() }.apply { font = JBUI.Fonts.smallFont(); toolTipText = "Stop the commit. Nothing is committed" }

  /** True while the controls are filled from the state: a change made then is not the user's. */
  private var filling = false
  private var state: CommitAreaState? = null

  /** The keys of the two buttons. They hold while the focus is in the window that [registerKeys] names. */
  private val commitKey = KeyStroke.getKeyStroke(KeyEvent.VK_K, if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK)
  private val pushKey = KeyStroke.getKeyStroke(KeyEvent.VK_K, (if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK) or InputEvent.ALT_DOWN_MASK)

  init {
    isOpaque = false
    border = JBUI.Borders.empty(0)
    add(repositoryRow)
    add(JPanel(VerticalLayout(JBUI.scale(4))).apply {
      isOpaque = false
      add(JPanel(BorderLayout()).apply {
        isOpaque = false
        add(label, BorderLayout.WEST)
        add(generateButton, BorderLayout.EAST)
      })
      add(object : JPanel(BorderLayout()) {
        init {
          isOpaque = false
          // One pixel for the line, then 6 by 8 px around the text.
          border = JBUI.Borders.empty(7, 9)
          add(messageScroll, BorderLayout.CENTER)
        }

        override fun paintComponent(g: java.awt.Graphics) {
          val g2 = g.create() as java.awt.Graphics2D
          try {
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE)
            val arc = JBUI.scale(6) * 2f
            // Half a pixel inside the bounds: each of the four edges is one whole pixel of the line colour.
            val box = java.awt.geom.RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            g2.color = J3Colors.window
            g2.fill(box)
            g2.color = if (message.isFocusOwner) JBUI.CurrentTheme.Focus.focusColor() else J3Colors.line
            g2.draw(box)
          }
          finally {
            g2.dispose()
          }
        }
      })
    })
    add(generateLine)
    add(offer)
    add(amend)
    // The two buttons at the left, 6 px apart, and ⋮ at the right edge, as the board has them.
    add(JPanel(BorderLayout()).apply {
      isOpaque = false
      add(JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
        add(commitButton)
        add(Box.createHorizontalStrut(JBUI.scale(6)))
        add(pushButton)
      }, BorderLayout.WEST)
      add(moreButton, BorderLayout.EAST)
    })
    add(JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
      isOpaque = false
      add(note, BorderLayout.CENTER)
      add(JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply { isOpaque = false; add(stop) }, BorderLayout.EAST)
    })
    message.document.addDocumentListener(object : DocumentAdapter() {
      override fun textChanged(e: DocumentEvent) {
        if (!filling) actions.drafted(CommitDraft(message.text, amend.isSelected))
        // The box grows and shrinks with the text. The scroll pane ends a validation: the area itself is laid out again.
        messageScroll.revalidate()
        this@CommitArea.revalidate()
      }
    })
    // A text wraps into other rows at another width: the height is worked out again for the width the box has now.
    message.addComponentListener(object : java.awt.event.ComponentAdapter() {
      private var width = -1
      override fun componentResized(e: java.awt.event.ComponentEvent) {
        if (message.width == width) return
        width = message.width
        messageScroll.revalidate()
        this@CommitArea.revalidate()
      }
    })
    message.addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    note.isVisible = false
    stop.isVisible = false
  }

  /**
   * Gives the two commit buttons their keys for as long as the focus is inside [window]. A key runs what a press
   * of its button runs, and nothing when the button cannot be pressed.
   */
  fun registerKeys(window: JComponent) {
    fun key(stroke: KeyStroke, andPush: Boolean) = object : WindowKeyAction() {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = isShowing && state?.commit == true && (!andPush || state?.pushShown == true)
      }

      override fun actionPerformed(e: AnActionEvent) {
        if (isShowing && state?.commit == true && (!andPush || state?.pushShown == true)) actions.commit(andPush)
      }
    }.registerCustomShortcutSet(CustomShortcutSet(stroke), window)
    key(commitKey, andPush = false)
    key(pushKey, andPush = true)
  }

  /** Draws [state] with what the user typed and ticked in [draft]. The box is filled only when it says something else. */
  fun show(state: CommitAreaState, draft: CommitDraft, generate: GenerateView = GenerateView(), files: Int = 0, agentReady: Boolean = true) {
    this.state = state
    val button = j3.git.generateButton(generate.state, files, draft.amend, agentReady)
    generateButton.text = button.label
    generateButton.isEnabled = button.enabled && !state.running
    generateButton.toolTipText = button.tooltip
    when (val now = generate.state) {
      is j3.git.GenerateState.Running -> {
        generateLine.text = generatingNote(generate.agent, generate.files)
        generateLine.foreground = J3Colors.dim
      }
      is j3.git.GenerateState.Failed -> {
        generateLine.text = j3.git.generateFailure(now.reason)
        generateLine.foreground = J3Colors.red
      }
      else -> generateLine.text = ""
    }
    generateLine.isVisible = generateLine.text.isNotEmpty()
    val offered = (generate.state as? j3.git.GenerateState.Offered)?.text
    // Drawn with each line cut as j3 shows a line; `Use it` takes the message whole.
    offeredText.text = offered?.lines()?.joinToString("\n") { j3.git.shownLine(it) }.orEmpty()
    offer.isVisible = offered != null
    filling = true
    try {
      isVisible = state.shown
      if (message.text != draft.message) {
        message.text = draft.message
        // A message that was not typed here is shown from its first line.
        message.caretPosition = 0
      }
      repositoryRow.isVisible = state.commitIn != null
      // A choice when there is one to make, and plain words when there is none.
      repository.isVisible = state.repositories.isNotEmpty()
      repository.text = state.commitIn.orEmpty()
      repositoryWords.isVisible = state.repositories.isEmpty()
      repositoryWords.text = state.commitIn.orEmpty()
      before.text = state.before.orEmpty()
      before.isVisible = state.before != null
      amend.isSelected = draft.amend
      amend.isEnabled = state.amend
      message.isEditable = !state.running
      commitButton.isEnabled = state.commit
      pushButton.isEnabled = state.commit
      pushButton.isVisible = state.pushShown
      val (commitTip, pushTip) = commitTooltips(state, KeymapUtil.getKeystrokeText(commitKey), KeymapUtil.getKeystrokeText(pushKey))
      commitButton.toolTipText = commitTip
      pushButton.toolTipText = pushTip
      note.text = state.note.orEmpty()
      note.isVisible = state.note != null
      note.foreground = if (state.problem) J3Colors.red else J3Colors.dim
      stop.isVisible = state.running
    }
    finally {
      filling = false
    }
    revalidate()
    repaint()
  }

  /** For the dev commands: types [text] into the box, as the keyboard does. */
  fun type(text: String) {
    message.text = text
    message.caretPosition = 0
  }

  /** For the dev commands: presses `Generate` when it can be pressed. */
  fun pressGenerate(): Boolean {
    if (!generateButton.isVisible || !generateButton.isEnabled) return false
    generateButton.doClick()
    return true
  }

  /** Whether Amend is ticked. */
  fun amendTicked(): Boolean = amend.isSelected

  /** Whether Amend can be ticked now: not while the area is hidden or a commit runs. */
  fun amendEnabled(): Boolean = amend.isEnabled

  /** For the dev commands: ticks or unticks Amend, as a click does. */
  fun tickAmend(on: Boolean) {
    if (amend.isSelected != on) amend.doClick()
  }

  /** For the dev commands: presses `Commit`, or `Commit and Push…`, when the button can be pressed. */
  fun press(andPush: Boolean): Boolean {
    val button = if (andPush) pushButton else commitButton
    if (!button.isVisible || !button.isEnabled) return false
    button.doClick()
    return true
  }

  /** A line for whoever checks the area without looking at it. */
  fun describe(): String = if (!isVisible) "hidden" else
    (state?.commitIn?.let { "in='$it' choices=${state?.repositories?.map { choice -> choice.second }} before='${state?.before.orEmpty()}' " }.orEmpty()) +
    "message='${message.text.lines().firstOrNull().orEmpty()}' rows=${messageScroll.height / rowHeight().coerceAtLeast(1)} amend=${amend.isSelected}${if (amend.isEnabled) "" else " (off)"} " +
    "commit=${if (commitButton.isEnabled) "on" else "off"} '${commitButton.toolTipText}' " +
    "push=${if (!pushButton.isVisible) "none" else if (pushButton.isEnabled) "on" else "off"} '${pushButton.toolTipText}' more='${moreAction.templatePresentation.text}' " +
    "note='${note.text}'${if (stop.isVisible) " [Stop]" else ""} " +
    "generate=${if (generateButton.isEnabled) "on" else "off"} '${generateButton.text}' tip='${generateButton.toolTipText}' line='${generateLine.text}' offered='${offeredText.text.lines().firstOrNull().orEmpty()}'"
}
