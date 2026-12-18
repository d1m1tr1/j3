package j3.actions

import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBUI
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.worktrees.shownName
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.TextAttribute
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel

/** The same code size in the command table and in the paths. */
internal fun monoFont(): Font {
  val secondary = KitSwingType().secondary
  val family = com.intellij.openapi.application.ApplicationManager.getApplication()
    ?.getService(com.intellij.openapi.editor.colors.EditorColorsManager::class.java)?.globalScheme?.editorFontName ?: Font.MONOSPACED
  return secondary.deriveFont(mapOf(TextAttribute.FAMILY to family))
}

private fun smooth(g: Graphics): Graphics2D = (g.create() as Graphics2D).apply {
  setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
  setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
  com.intellij.ide.ui.UISettings.setupAntialiasing(this)
}

/** A caption over a group of rows: small capitals, spaced, dim. */
internal fun caption(text: String): JBLabel = JBLabel(text.uppercase()).apply {
  font = KitSwingType().badge.deriveFont(mapOf(TextAttribute.WEIGHT to TextAttribute.WEIGHT_SEMIBOLD, TextAttribute.TRACKING to 0.06f))
  foreground = KitSwing.color(KitColor.InkMuted)
  border = JBUI.Borders.emptyBottom(KitSpace.s1)
}

/** Words that wrap at [width], in [color]: [html] is the body of the label. A px of Swing's HTML is 1.3 px of the panel. */
internal fun wrapped(html: String, width: Int, color: Color, style: Font = KitSwingType().body): JBLabel = JBLabel("<html><div style='width:${(width / 1.3).toInt()}px'>$html</div></html>").apply {
  font = style
  foreground = color
}

/**
 * A row with a tick, as the board draws it: the box, the path in the fixed-width font, and a word about the file,
 * dim or as a warning. It is a check box to the keyboard and to a screen reader: Space turns it.
 */
internal class FileTick(val row: FileRow, onTurn: () -> Unit) : JCheckBox() {
  private val path = shownName(row.path)
  private val type = KitSwingType()
  private val mono = monoFont()

  init {
    isSelected = row.ticked
    isOpaque = false
    isRolloverEnabled = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    border = JBUI.Borders.empty()
    getAccessibleContext().accessibleName = listOfNotNull(path, row.note).joinToString(", ")
    toolTipText = if (row.warns && row.note != null) "${path}: ${row.note}" else null
    addActionListener { onTurn() }
  }

  private fun s(px: Int) = KitSwing.space(px)

  override fun getPreferredSize(): Dimension {
    val code = getFontMetrics(mono)
    val small = getFontMetrics(type.secondary)
    val words = code.stringWidth(path) + (row.note?.let { s(KitSpace.s2) + small.stringWidth(it) } ?: 0)
    return Dimension(s(KitSpace.s2) + s(14) + s(KitSpace.s2) + words + s(KitSpace.s2), s(type.sizes.controlH))
  }

  override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)

  override fun paintComponent(g: Graphics) {
    val g2 = smooth(g)
    try {
      val round = s(KitRadius.control) * 2f
      if (model.isRollover) {
        g2.color = KitSwing.color(KitColor.SurfaceControl)
        g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), round, round))
      }
      if (isFocusOwner) {
        g2.color = KitSwing.color(KitColor.FocusRing)
        g2.stroke = BasicStroke(1f)
        g2.draw(RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, round, round))
      }
      val box = s(14).toFloat()
      val left = s(KitSpace.s2).toFloat()
      val top = (height - box) / 2f
      val corner = s(KitRadius.control) * 2f
      if (isSelected) {
        g2.color = KitSwing.color(KitColor.Accent)
        g2.fill(RoundRectangle2D.Float(left, top, box, box, corner, corner))
        // The mark of the board, `M5 12l5 5 9-10` of a 24 px square, in the 10 px middle of the box.
        val unit = s(10) / 24f
        val x = left + (box - s(10)) / 2f
        val y = top + (box - s(10)) / 2f
        val mark = Path2D.Float().apply { moveTo(x + 5 * unit, y + 12 * unit); lineTo(x + 10 * unit, y + 17 * unit); lineTo(x + 19 * unit, y + 7 * unit) }
        g2.color = KitSwing.color(KitColor.InkOnAccent)
        g2.stroke = BasicStroke(3.2f * unit, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g2.draw(mark)
      }
      else {
        g2.color = KitSwing.color(KitColor.InkSubtle)
        g2.stroke = BasicStroke(s(1).toFloat())
        g2.draw(RoundRectangle2D.Float(left + 0.5f, top + 0.5f, box - 1f, box - 1f, corner, corner))
      }
      var at = left + box + s(KitSpace.s2)
      g2.font = mono
      g2.color = KitSwing.color(KitColor.Ink)
      val metrics = g2.fontMetrics
      val base = (height - metrics.height) / 2 + metrics.ascent
      g2.drawString(path, at, base.toFloat())
      at += metrics.stringWidth(path) + s(KitSpace.s2)
      row.note?.let { note ->
        g2.font = type.secondary
        g2.color = KitSwing.color(if (row.warns) KitColor.Warning else KitColor.InkMuted)
        g2.drawString(note, at, base.toFloat())
      }
    }
    finally {
      g2.dispose()
    }
  }
}

/** A button with a line around it, as the board draws `Add path`. */
internal class LineButton(text: String) : JButton(text) {
  init {
    isOpaque = false
    isContentAreaFilled = false
    isBorderPainted = false
    isRolloverEnabled = true
    font = KitSwingType().body
    foreground = KitSwing.color(KitColor.Ink)
    border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s3)
  }

  override fun paintComponent(g: Graphics) {
    val g2 = smooth(g)
    try {
      val round = KitSwing.space(KitRadius.control) * 2f
      val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, round, round)
      if (model.isRollover && isEnabled) {
        g2.color = KitSwing.color(KitColor.SurfaceControl)
        g2.fill(shape)
      }
      g2.color = KitSwing.color(if (isFocusOwner) KitColor.FocusRing else KitColor.BorderStrong)
      g2.stroke = BasicStroke(1f)
      g2.draw(shape)
      g2.font = font
      g2.color = KitSwing.color(if (isEnabled) KitColor.Ink else KitColor.InkSubtle)
      val metrics = g2.fontMetrics
      g2.drawString(text, (width - metrics.stringWidth(text)) / 2f, ((height - metrics.height) / 2 + metrics.ascent).toFloat())
    }
    finally {
      g2.dispose()
    }
  }
}

/** One tab of the row of tabs: its name, a number beside it, and the accent line under the one that is shown. */
internal class TabButton(private val name: String, private val count: () -> String?, private val shown: () -> Boolean, onPick: () -> Unit) : JButton(name) {
  init {
    isOpaque = false
    isContentAreaFilled = false
    isBorderPainted = false
    font = KitSwingType().body
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener { onPick() }
  }

  private fun words(): Int = getFontMetrics(font).let { metrics -> metrics.stringWidth(name) + (count()?.let { metrics.stringWidth(" $it") } ?: 0) }

  override fun getPreferredSize(): Dimension = Dimension(words() + KitSwing.space(KitSpace.s3) * 2, KitSwing.space(KitSwingType().sizes.controlH + KitSpace.s1))
  override fun getMinimumSize(): Dimension = preferredSize
  override fun getMaximumSize(): Dimension = preferredSize

  override fun paintComponent(g: Graphics) {
    val g2 = smooth(g)
    try {
      val on = shown()
      getAccessibleContext().accessibleName = listOfNotNull(name, count()).joinToString(" ") + if (on) ", shown" else ""
      g2.font = font
      val metrics = g2.fontMetrics
      val base = (height - KitSwing.space(KitSpace.s0_5) - metrics.height) / 2 + metrics.ascent
      var at = KitSwing.space(KitSpace.s3)
      g2.color = KitSwing.color(if (on) KitColor.Ink else KitColor.InkMuted)
      g2.drawString(name, at, base)
      at += metrics.stringWidth("$name ")
      count()?.let {
        g2.color = KitSwing.color(KitColor.InkMuted)
        g2.drawString(it, at, base)
      }
      if (on) {
        g2.color = KitSwing.color(KitColor.Accent)
        g2.fillRect(0, height - KitSwing.space(KitSpace.s0_5), width, KitSwing.space(KitSpace.s0_5))
      }
      if (isFocusOwner) {
        g2.color = KitSwing.color(KitColor.FocusRing)
        g2.stroke = BasicStroke(1f)
        g2.draw(RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - KitSwing.space(KitSpace.s1).toFloat(), KitSwing.space(KitRadius.control) * 2f, KitSwing.space(KitRadius.control) * 2f))
      }
    }
    finally {
      g2.dispose()
    }
  }
}

/**
 * The tab "Files for worktrees" as its board draws it: the files the `j3.json` of the project lists, each with a
 * tick, the files that were found in the project and that git does not track, and a field to add a path. Shows
 * names only. [onChange] runs after every change of a tick. On the UI thread.
 */
internal class WorktreeFilesPanel(
  private val files: FilesTarget, width: Int,
  /** Asks the disk whether a path stays in the project ([staysInside]), off the UI thread, and gives the answer on it. Null: asked as the dialog does. */
  askInside: ((path: String, then: (Boolean) -> Unit) -> Unit)? = null,
  private val onChange: () -> Unit,
) : JPanel(BorderLayout()) {
  private val askInside: (String, (Boolean) -> Unit) -> Unit = askInside ?: { path, then ->
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    val modality = com.intellij.openapi.application.ModalityState.stateForComponent(this)
    application.executeOnPooledThread {
      val inside = staysInside(java.nio.file.Path.of(files.folder), path)
      application.invokeLater({ then(inside) }, modality)
    }
  }

  /** The rows as they are now. */
  var tab: FilesTab = filesTab(files.listed, files.found.names)
    private set

  private val copied = JPanel(VerticalLayout(KitSwing.space(KitSpace.s0_5))).apply { isOpaque = false }
  private val found = JPanel(VerticalLayout(KitSwing.space(KitSpace.s0_5))).apply { isOpaque = false }
  private val field = JBTextField()
  private val refusal = JBLabel().apply { font = KitSwingType().secondary; foreground = KitSwing.color(KitColor.Warning); isVisible = false }
  private val inner = width - 2 * KitSwing.space(KitSpace.s4)

  init {
    isOpaque = false
    val content = JPanel(VerticalLayout(KitSwing.space(KitSpace.s4))).apply {
      isOpaque = false
      border = JBUI.Borders.empty(KitSpace.s4, KitSpace.s4)
    }
    content.add(wrapped(FILES_INTRO, inner, KitSwing.color(KitColor.InkMuted)))
    files.elsewhere?.let { content.add(wrapped(escape(it), inner, KitSwing.color(KitColor.InkMuted), KitSwingType().secondary)) }
    if (files.problem != null) {
      content.add(wrapped(escape(files.problem), inner, KitSwing.color(KitColor.Warning)))
    }
    else {
      content.add(copied)
      content.add(found)
      field.font = monoFont()
      field.emptyText.text = "path/in/the/project"
      field.emptyText.setFont(monoFont())
      // A field that is typed in keeps its ground and its line: a select has neither.
      field.background = KitSwing.color(KitColor.SurfaceSunken)
      field.foreground = KitSwing.color(KitColor.Ink)
      field.border = javax.swing.BorderFactory.createCompoundBorder(
        com.intellij.ui.RoundedLineBorder(KitSwing.color(KitColor.BorderStrong), KitSwing.space(KitRadius.control) * 2, 1),
        JBUI.Borders.empty(KitSpace.s1, KitSpace.s2),
      )
      field.accessibleContext.accessibleName = "Path of a file in the project"
      field.preferredSize = Dimension(field.preferredSize.width, maxOf(field.preferredSize.height, KitSwing.space(KitSwingType().sizes.controlH)))
      val add = LineButton("Add path")
      val adding = JPanel(BorderLayout(KitSwing.space(KitSpace.s2), 0)).apply {
        isOpaque = false
        add(field, BorderLayout.CENTER)
        add(add, BorderLayout.EAST)
      }
      add.addActionListener { addTyped() }
      field.addActionListener { addTyped() }
      content.add(adding)
      content.add(refusal)
      content.add(wrapped(FILES_FOOT, inner, KitSwing.color(KitColor.InkMuted), KitSwingType().secondary))
    }
    val scroll = JBScrollPane(content).apply {
      border = JBUI.Borders.empty()
      isOpaque = false
      viewport.isOpaque = false
      horizontalScrollBarPolicy = javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    add(scroll, BorderLayout.CENTER)
    fill()
  }

  private fun escape(text: String) = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text)

  /** A click on the row of [path]: its tick is the other way. */
  fun turn(path: String) {
    tab = toggled(tab, path)
    fill()
    onChange()
  }

  /** `Add path` with [typed]; what the text of it is refused for, null when the text is taken: the disk is asked then, and [refused] says its answer. */
  fun add(typed: String): String? {
    field.text = typed
    addTyped()
    return refused
  }

  /** What is said of the last `Add path`; null when the path was taken, and while the disk is asked. */
  val refused: String? get() = refusal.text.takeIf { refusal.isVisible }

  /** Counts the presses of `Add path`: an answer of the disk is of the press that asked for it, and of no later one. */
  private var asked = 0

  private fun addTyped() {
    val typed = field.text
    // What the text already says no to is said at once. The disk is asked about the rest, off the UI thread.
    val press = ++asked
    val first = addPath(tab, typed)
    if (first is AddPath.No) return said(first, typed)
    // What was said of the path before this one is said no longer.
    refusal.isVisible = false
    askInside(typed.trim()) { inside ->
      // Pressed again meanwhile: this answer is of the older press.
      if (asked == press) said(addPath(tab, typed) { inside }, typed)
    }
  }

  /** Shows what came of `Add path` with [typed]. */
  private fun said(added: AddPath, typed: String) {
    when (added) {
      is AddPath.No -> {
        refusal.text = added.reason
        refusal.isVisible = true
      }
      is AddPath.Added -> {
        tab = added.tab
        // What was typed after the press stays in the field.
        if (field.text == typed) field.text = ""
        refusal.isVisible = false
        fill()
        onChange()
      }
    }
    revalidate()
    repaint()
  }

  /** Builds the rows anew from [tab]. The keyboard stays on the row it was on. */
  private fun fill() {
    val focused = (java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner as? FileTick)?.row?.path
    fun rows(into: JPanel, title: String, rows: List<FileRow>, none: String?) {
      into.removeAll()
      into.isVisible = rows.isNotEmpty() || none != null
      if (!into.isVisible) return
      into.add(caption(title))
      if (rows.isEmpty()) into.add(JBLabel(none.orEmpty()).apply { font = KitSwingType().secondary; foreground = KitSwing.color(KitColor.InkSubtle); border = JBUI.Borders.empty(KitSpace.s1, KitSpace.s2) })
      for (row in rows) {
        val tick = FileTick(row) { turn(row.path) }
        into.add(tick)
        if (row.path == focused) javax.swing.SwingUtilities.invokeLater { tick.requestFocusInWindow() }
      }
    }
    rows(copied, FILES_COPIED, tab.copied, FILES_NONE_LISTED)
    rows(found, FILES_FOUND, tab.found, files.found.problem)
    revalidate()
    repaint()
  }
}

const val FILES_INTRO = "A new worktree holds only what git tracks. The files ticked here are copied into each new worktree of this project, before its setup commands run. A file the worktree already has is never replaced."
const val FILES_COPIED = "Copied into each new worktree"
const val FILES_FOUND = "Found in this project, not tracked by git"
const val FILES_NONE_LISTED = "No file is listed yet. Tick one below, or add a path."
const val FILES_FOOT = "Files only, inside this project, up to 1 MB each. j3 copies them and never shows or logs what is in them. The list is kept in <span style=\"font-family:monospace\">j3.json</span> as <span style=\"font-family:monospace\">copyToWorktree</span>."
const val FILES_SOUTH = "Worktrees that exist are not changed. Details › Agent setup offers Copy now for the thread in front."
