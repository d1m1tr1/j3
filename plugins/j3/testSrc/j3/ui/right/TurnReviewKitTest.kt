package j3.ui.right

import com.intellij.ui.JBColor
import com.intellij.ui.components.JBList
import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.ui.diff.reviewButton
import j3.ui.kit.KitColor
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.SwingUtilities

class TurnReviewKitTest {
  @Test
  fun `a narrow selected row keeps its counts and spoken path and resets its colours on reuse`() = SwingUtilities.invokeAndWait {
    val original = !JBColor.isBright()
    try {
      for (dark in listOf(false, true)) {
        JBColor.setDark(dark)
        val change = FileChange("src/nested/Count.kt", ChangeKind.MODIFIED, 8, 3, binary = false, committed = false)
        val row = ChangeRow.File(change, "Count.kt", viewed = true, folder = "src/nested")
        val list = JBList<ChangeRow>(listOf(row))
        val view = ChangeRowView { false }
        for (selected in listOf(true, false)) {
          view.getListCellRendererComponent(list, row, 0, selected, selected)
          val path = view.components.filterIsInstance<ChangeFileText>().single()
          val counts = (view.layout as java.awt.BorderLayout).getLayoutComponent(java.awt.BorderLayout.EAST)
          assertEquals(KitSwing.color(if (selected) KitColor.InkOnSelectionMuted else KitColor.InkMuted), path.folderInk)
          val inks = view.countInks()
          assertEquals(KitSwing.color(if (selected) KitColor.Ink else KitColor.Success).rgb, inks["+8"])
          assertEquals(KitSwing.color(if (selected) KitColor.Ink else KitColor.Danger).rgb, inks["−3"])
          val spoken = view.accessibleContext.accessibleName
          for (word in listOf("src/nested", "Count.kt", "+8", "−3", "viewed")) assertTrue(word in spoken, spoken)
          assertTrue(view.preferredSize.height >= KitSwing.space(KitSwingType().sizes.row1))
          for (width in listOf(180, 344)) {
            view.setSize(KitSwing.space(width), view.preferredSize.height)
            view.doLayout()
            assertTrue(path.x + path.width <= counts.x)
            assertTrue(counts.x + counts.width <= view.width)
            assertEquals(counts.preferredSize.width, counts.width)
            capture(view, "row-$dark-$selected-$width")
          }
        }
      }
    }
    finally {
      JBColor.setDark(original)
    }
  }

  @Test
  fun `the last file keeps a disabled control and compact actions remain keyboard accessible`() = SwingUtilities.invokeAndWait {
    val button = reviewButton("Next file")
    val sizes = KitSwingType().sizes
    var presses = 0
    button.addActionListener { presses++ }
    button.isEnabled = false
    button.doClick(0)
    assertEquals(0, presses)
    assertTrue(button.preferredSize.height >= KitSwing.space(sizes.controlH))
    button.compact = true
    button.isEnabled = true
    assertTrue(button.isFocusable)
    assertTrue(button.preferredSize.height >= KitSwing.space(sizes.row1))
    for (key in listOf("pressed SPACE", "released SPACE")) {
      val action = button.inputMap.get(javax.swing.KeyStroke.getKeyStroke(key))
      button.actionMap.get(action).actionPerformed(java.awt.event.ActionEvent(button, 0, key))
    }
    assertEquals(1, presses)
  }

  @Test
  fun `a failed commit keeps the message and allows a retry without pushing`() = SwingUtilities.invokeAndWait {
    val calls = mutableListOf<Boolean>()
    val area = CommitArea(CommitAreaActions(commit = { calls.add(it) }, stop = {}, drafted = { error("Unexpected draft change") }))
    val draft = CommitDraft("Count visible files")
    val running = CommitAreaState(true, commit = false, pushShown = false, amend = false, note = null, problem = false, running = true)
    area.show(running, draft)
    assertFalse(area.press(false))
    area.show(running.copy(commit = true, note = "Hook refused", problem = true, running = false), draft)
    assertTrue("message='Count visible files'" in area.describe())
    assertTrue("note='Hook refused'" in area.describe())
    assertFalse(area.press(true))
    assertTrue(area.press(false))
    assertEquals(listOf(false), calls)
  }

  private fun capture(view: JComponent, name: String) {
    if (System.getenv("J3_TURN_SHOTS") != "1") return
    val dir = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve("turn")
    Files.createDirectories(dir)
    val image = BufferedImage(view.width, view.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      view.paint(graphics)
    }
    finally {
      graphics.dispose()
    }
    assertTrue(ImageIO.write(image, "png", dir.resolve("$name.png").toFile()))
  }
}
