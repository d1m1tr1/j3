package j3.ui.windows

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import j3.ui.J3Colors
import j3.ui.right.ChangeScope
import j3.ui.right.ScopeMenu
import j3.ui.right.scopeLabel
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.SwingConstants

/** The boards draw the icons of a header always, not only under the pointer. */
internal fun keepHeaderIcons(toolWindow: ToolWindow) {
  toolWindow.component.putClientProperty(ToolWindowContentUi.DONT_HIDE_TOOLBAR_IN_HEADER, true)
}

/**
 * A choice in a header whose list does not fit as tabs or is not fixed ([j3.ui.choiceControl]): its value as small
 * text and a chevron, with no outline; the list opens under it. A click runs [onClick].
 */
internal class HeaderChoice(private val onClick: (JComponent) -> Unit) : JBLabel() {
  /** One choice is no choice: plain words, no chevron, nothing to open and nothing for the keyboard. */
  var plain: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      icon = if (value) null else AllIcons.General.ChevronDown
      isFocusable = !value
      cursor = if (value) Cursor.getDefaultCursor() else Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
      revalidate()
      repaint()
    }

  init {
    icon = AllIcons.General.ChevronDown
    horizontalTextPosition = SwingConstants.LEFT
    iconTextGap = JBUI.scale(4)
    font = JBUI.Fonts.smallFont()
    border = JBUI.Borders.empty(1, 8)
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    // As a closed select is: reached with Tab, and every key of a closed select opens the list ([j3.ui.closedKey]).
    isFocusable = true
    for (code in listOf(java.awt.event.KeyEvent.VK_SPACE, java.awt.event.KeyEvent.VK_ENTER, java.awt.event.KeyEvent.VK_DOWN, java.awt.event.KeyEvent.VK_UP,
                        java.awt.event.KeyEvent.VK_HOME, java.awt.event.KeyEvent.VK_END)) {
      val key = j3.ui.closedKey(code) ?: continue
      registerKeyboardAction({ open(j3.ui.OpenHow(key, null)) }, javax.swing.KeyStroke.getKeyStroke(code, 0), WHEN_FOCUSED)
    }
    // A letter typed opens the list at the row that begins with it.
    addKeyListener(object : java.awt.event.KeyAdapter() {
      override fun keyTyped(e: java.awt.event.KeyEvent) {
        if (e.isControlDown || e.isMetaDown || e.isAltDown || !Character.isLetterOrDigit(e.keyChar)) return
        open(j3.ui.OpenHow(j3.ui.ClosedKey.OPEN, e.keyChar))
        e.consume()
      }
    })
    addFocusListener(object : java.awt.event.FocusAdapter() {
      override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
      override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
    })
    addMouseListener(object : MouseAdapter() {
      override fun mousePressed(e: MouseEvent) {
        if (isEnabled && !plain) onClick(this@HeaderChoice)
      }
    })
  }

  /** Opens the list as [how] asks: the list that [onClick] makes takes it, and nothing of it is left for another list. */
  private fun open(how: j3.ui.OpenHow) {
    if (!isEnabled || plain) return
    j3.ui.NextOpening.next = how
    try {
      onClick(this)
    }
    finally {
      j3.ui.NextOpening.take()
    }
  }

  override fun paintComponent(g: Graphics) {
    // No outline of its own: only the keyboard draws one, round the words it is on.
    if (isFocusOwner) {
      val g2 = g.create() as Graphics2D
      try {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = JBUI.CurrentTheme.Focus.focusColor()
        val arc = JBUI.scale(6) * 2
        g2.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
      }
      finally {
        g2.dispose()
      }
    }
    super.paintComponent(g)
  }
}

/**
 * The scopes of a header, as [j3.ui.choiceControl] says for them: tabs with every scope on show while they fit, the
 * select ([HeaderChoice]) when they do not, plain words for one scope. [control] says which, for the tabs' [words].
 */
internal class HeaderScopes(private val onPick: (Int) -> Unit, onOpen: (JComponent) -> Unit) : javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)) {
  val tabs = j3.ui.J3Tabs { onPick(it) }
  val choice = HeaderChoice(onOpen)

  init {
    isOpaque = false
    border = JBUI.Borders.emptyLeft(4)
    add(tabs)
    add(choice)
    tabs.isVisible = false
  }

  /** Says the scopes: as tabs the [words] with the one at [picked], as a select the [label]. On the UI thread. */
  fun show(words: List<j3.ui.TabWord>, picked: Int, label: String, control: j3.ui.Control, tip: String) {
    tabs.show(words.map { it.copy(tip = it.tip ?: tip) }, picked)
    if (choice.text != label) choice.text = label
    choice.toolTipText = tip
    choice.plain = control == j3.ui.Control.TEXT
    val asTabs = control == j3.ui.Control.TABS
    if (tabs.isVisible != asTabs || choice.isVisible == asTabs) {
      tabs.isVisible = asTabs
      choice.isVisible = !asTabs
    }
    revalidate()
    repaint()
  }

  /** For a dev run: what is drawn, in counts. No label: the one of the branch scope names a branch. */
  fun said(): String = if (tabs.isVisible) "tabs=${tabs.said().size} picked=${tabs.picked}" else if (choice.plain) "text" else "select"
}

/**
 * The scope of Changes beside the window's title: tabs with every scope on show while they fit there, else a select
 * that says the scope and lists the others under it ([HeaderScopes]). [control] says which for the width the window has.
 */
internal class ScopeAction(
  private val menu: () -> ScopeMenu?, private val shown: () -> ChangeScope?, private val pick: (ChangeScope) -> Unit,
  /** What the scopes say under the pointer. */
  private val tip: () -> String = { "Which changes are listed" },
  private val control: () -> j3.ui.Control = { j3.ui.Control.SELECT },
) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = menu()
    // A thread with no repository has no scopes, and neither has no thread.
    e.presentation.isEnabledAndVisible = now != null
    e.presentation.text = now?.label.orEmpty()
    e.presentation.description = tip()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  /** The components that were made for this action. One that is gone is forgotten. */
  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HeaderScopes, Boolean>())

  /**
   * Says the scope of the list in every header now. The toolbar asks [update] only now and then: a header that
   * waited for it said the scope of the list before.
   */
  fun refresh() {
    for (scopes in made) fill(scopes)
  }

  private fun fill(scopes: HeaderScopes) {
    val now = menu()
    scopes.isVisible = now != null
    if (now == null) return
    scopes.show(now.entries.map { j3.ui.TabWord(scopeLabel(it, now.base)) }, now.entries.indexOf(shown()), now.label, control(), tip())
  }

  /** For a dev run: what each header of this action draws. */
  fun said(): List<String> = made.filter { it.isShowing }.map { it.said() }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderScopes(
    // Every press asks for its scope: the pick of the list as it is drawn may be another that is on its way.
    onPick = { at -> menu()?.entries?.getOrNull(at)?.let(pick) },
    onOpen = { component ->
      val now = menu() ?: return@HeaderScopes
      val group = DefaultActionGroup()
      for (scope in now.entries) group.add(object : DumbAwareToggleAction(scopeLabel(scope, now.base)) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun isSelected(e: AnActionEvent) = shown() == scope
        override fun setSelected(e: AnActionEvent, state: Boolean) {
          // Every press asks for its scope, also a press on the entry that is ticked: the tick is of the list as it
          // is drawn, and a pick that is on its way may be another.
          pick(scope)
        }
      })
      val context = com.intellij.ide.DataManager.getInstance().getDataContext(component)
      j3.ui.selectPopup(null, group, context).showUnderneathOf(component)
    },
  ).also {
    made += it
    fill(it)
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderScopes)?.let { fill(it) }
  }
}

/** Words beside a window's title, dim: the thread the window is about. */
internal class DimTitleAction(private val words: () -> String?) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = words()
    e.presentation.isVisible = !now.isNullOrBlank()
    e.presentation.isEnabled = false
    e.presentation.text = now.orEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    DimTitle().apply { say(presentation.text.orEmpty()) }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? DimTitle)?.let {
      it.say(presentation.text.orEmpty())
      it.isVisible = presentation.isVisible
    }
  }
}

/**
 * `Review` in the header of Changes, at the right of the scope, as the board `ReviewButton` draws it: an outlined
 * button that says [shown]'s words, dim while it cannot be pressed, its tooltip under the pointer. A press runs
 * [press]. Not drawn while [shown] is null.
 */
internal class ReviewAction(private val shown: () -> j3.ui.right.ReviewShown?, private val press: () -> Unit) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    val now = shown()
    e.presentation.isVisible = now != null
    e.presentation.isEnabled = now?.enabled == true
    e.presentation.text = now?.words.orEmpty()
    e.presentation.description = now?.tooltip
  }

  override fun actionPerformed(e: AnActionEvent) = press()

  /** The buttons that were made for this action. One that is gone is forgotten. */
  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<j3.ui.diff.OutlineButton, Boolean>())

  /** Says Review in every header now: the toolbar asks [update] only now and then. */
  fun refresh() {
    for (button in made) fill(button)
  }

  private fun fill(button: j3.ui.diff.OutlineButton) {
    val now = shown()
    button.isVisible = now != null
    if (now == null) return
    if (button.text != now.words) button.text = now.words
    button.isEnabled = now.enabled
    button.toolTipText = now.tooltip
    button.parent?.revalidate()
  }

  /** For a dev run: presses the Review that is drawn, when it can be pressed. Says where it is: `header`, or `none`. */
  fun pressDrawn(): String {
    val button = made.firstOrNull { it.isShowing } ?: return "none"
    if (button.isEnabled) button.doClick()
    return "header"
  }

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    j3.ui.diff.OutlineButton("Review", small = true).apply {
      border = JBUI.Borders.empty(1, 10)
      addActionListener { press() }
    }.also {
      made += it
      fill(it)
    }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? j3.ui.diff.OutlineButton)?.let { fill(it) }
  }
}

/**
 * The count of the files Changes lists, in the header beside Review, as the board `ReviewButton` draws it: `18 files`,
 * dim, in the small font. Not drawn while nothing is read.
 */
internal class FilesCountAction(
  private val words: () -> String?,
  /** Whether a refresh runs after the first read: the turning mark stands before the count. */
  private val turning: () -> Boolean = { false },
) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    // Always in the toolbar: the toolbar asks this only now and then, and its label hides itself while there is no count.
    e.presentation.isVisible = true
    e.presentation.text = words().orEmpty()
  }

  override fun actionPerformed(e: AnActionEvent) {}

  private val made = java.util.Collections.newSetFromMap(java.util.WeakHashMap<JBLabel, Boolean>())

  /** Says the count in every header now: the toolbar asks [update] only now and then. */
  fun refresh() {
    for (label in made) fill(label)
  }

  private fun fill(label: JBLabel) {
    val now = words()
    val turns = turning()
    label.isVisible = now != null || turns
    label.icon = if (turns) com.intellij.ui.AnimatedIcon.Default.INSTANCE else null
    if (label.text != now.orEmpty()) label.text = now.orEmpty()
    label.parent?.revalidate()
    label.parent?.repaint()
  }

  /** For a dev run: what the header says, or `none`. */
  fun said(): String = made.firstOrNull { it.isShowing }?.text ?: "none"

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent =
    JBLabel().apply {
      foreground = j3.ui.J3Colors.dim
      font = JBUI.Fonts.smallFont()
      border = JBUI.Borders.emptyRight(j3.ui.right.HEADER_COUNT_GAP)
    }.also {
      made += it
      fill(it)
    }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? JBLabel)?.let { fill(it) }
  }
}
