package j3.ui.windows

import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.ui.JBColor
import j3.ui.kit.KitColor
import j3.ui.kit.KitSizes
import j3.ui.kit.KitSwing
import j3.ui.projectColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import javax.swing.Icon
import javax.swing.SwingUtilities

class BottomWindowsTest {
  @Test
  fun `the log and terminal use the same kit color for a project`() = SwingUtilities.invokeAndWait {
    val rows = listOf(
      ChooserRow.Head("j3", "/work/j3"),
      ChooserRow.Item("/work/j3", "j3", 0, true, true, null),
      ChooserRow.Item("/work/j3/lib", "lib", 1, false, false, "not initialised"),
      ChooserRow.Head("Atlas", "/work/Atlas"),
      ChooserRow.Item("/work/Atlas/api", "api", 0, false, false, "not attached"),
    )
    val actions = repositoryActions(rows) { _, _ -> error("Opening the chooser changed the filter") }
      .filterNot { it is Separator }
    assertEquals(listOf("j3", "    j3", "        lib  ·  not initialised", "Atlas", "    api  ·  not attached"),
                 actions.map { it.templatePresentation.text })
    assertEquals(listOf(actions[1]), actions.filterIsInstance<DumbAwareToggleAction>())
    val original = !JBColor.isBright()
    try {
      for ((index, head) in rows.withIndex()) {
        if (head !is ChooserRow.Head) continue
        val log = requireNotNull(actions[index].templatePresentation.icon)
        val tab = requireNotNull(terminalProjectDot(null, head.project + "/"))
        for (dark in listOf(false, true)) {
          JBColor.setDark(dark)
          val expected = java.awt.Color(KitColor.projects[projectColor(head.name)].of(dark)).rgb
          assertEquals(expected, center(log))
          assertEquals(expected, center(tab))
        }
      }
    }
    finally {
      JBColor.setDark(original)
    }
  }

  @Test
  fun `terminal tabs keep their icon until the project changes or only one project remains`() {
    val dot = requireNotNull(terminalProjectDot(null, "/work/j3"))
    assertSame(dot, terminalProjectDot(dot, "/work/j3"))
    assertNotSame(dot, terminalProjectDot(dot, "/work/Atlas"))
    assertNull(terminalProjectDot(dot, null))
  }

  @Test
  fun `the terminal of an agent's own program has the badge of the agent`() {
    val badge = requireNotNull(terminalTabIcon(null, "/work/j3", "claude"))
    assertEquals(j3.ui.chat.ThreadTabIcon(requireNotNull(j3.ui.chat.threadTabMark("claude", "Claude Code", j3.ui.ThreadStatus.IDLE))), badge)
    assertSame(badge, terminalTabIcon(badge, null, "claude"))
    assertNotSame(badge, terminalTabIcon(badge, null, "codex"))
    assertNull(terminalTabIcon(null, null, null))
    assertEquals("/work/j3", (terminalTabIcon(null, "/work/j3", null) as TerminalProjectDot).project)
  }

  @Test
  fun `both menus have sentence case titles`() {
    assertEquals("Repositories", bottomWords("log.repositories"))
    assertEquals("New terminal in", bottomWords("terminal.folder"))
  }

  private fun center(icon: Icon): Int {
    val size = KitSwing.space(KitSizes.ICON)
    assertEquals(size, icon.iconWidth)
    assertEquals(size, icon.iconHeight)
    val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
      icon.paintIcon(null, graphics, 0, 0)
    }
    finally {
      graphics.dispose()
    }
    assertEquals(0, image.getRGB(0, 0))
    return image.getRGB(size / 2, size / 2)
  }
}
