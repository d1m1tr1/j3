package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space as px
import j3.ui.kit.KitSwingType
import j3.ui.kit.swingColor
import j3.ui.panel.ThreadPanelState
import java.awt.Font
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.accessibility.AccessibleRole
import javax.imageio.ImageIO
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TitleBarTest {
  private val now = 10_000_000L

  private fun thread(id: String = "A", state: ThreadState = ThreadState.IDLE, title: String = "Fix paste into composer") =
    J3Thread(id, title, "/x/j3", "replay", null, state, sessionId = "s", createdAt = 1, updatedAt = 1)

  private fun panel(branch: String? = null, head: String? = null, worktree: Boolean = false, scratch: Boolean = false) = ThreadPanelState(
    threadId = "A", title = "Fix paste into composer", folderLabel = if (worktree) "Worktree" else "Project folder", folder = "/x/j3", branch = branch,
    scripts = emptyList(), problem = null, worktreeNote = null, scratch = scratch, headBranch = head, worktree = worktree,
  )

  @Test
  fun `the branch widget names the branch of the thread in front, and marks a worktree j3 made`() {
    assertEquals(BranchWidget("j3/paste-fix", worktree = true), branchWidget(panel(branch = "j3/paste-fix", head = "j3/paste-fix", worktree = true)))
    // A thread in the checkout itself: the branch the folder is on.
    assertEquals(BranchWidget("main", worktree = false), branchWidget(panel(head = "main")))
  }

  @Test
  fun `there is no branch widget with no thread, for a thread with no project, and while the branch is not known`() {
    assertNull(branchWidget(null))
    assertNull(branchWidget(panel(head = "main", scratch = true)))
    assertNull(branchWidget(panel()))
  }

  @Test
  fun `the popup of the branch widget says the folder, the branch and what it started from`() {
    assertEquals(listOf("/x/j3", "j3/paste-fix · from main"), branchPopupLines(panel(branch = "j3/paste-fix", worktree = true).copy(baseBranch = "main")))
    assertEquals(listOf("/x/j3", "main"), branchPopupLines(panel(head = "main")))
    assertEquals(listOf("/x/j3", "main"), branchPopupLines(panel(head = "main").copy(baseBranch = "main")))
    assertEquals(listOf("/x/j3"), branchPopupLines(panel()))
  }

  @Test
  fun `the popup of the branch widget has each line as a row of its own, above Copy Path`() {
    assertEquals(
      listOf(BranchPopupRow("/x/j3", info = true), BranchPopupRow("j3/paste-fix · from main", info = true), BranchPopupRow("Copy Path", info = false), BranchPopupRow("Show Git Log", info = false)),
      branchPopupRows(panel(branch = "j3/paste-fix", worktree = true).copy(baseBranch = "main")),
    )
    assertEquals(listOf(BranchPopupRow("/x/j3", info = true), BranchPopupRow("Copy Path", info = false), BranchPopupRow("Show Git Log", info = false)), branchPopupRows(panel()))
  }

  @Test
  fun `a running time is said in its largest units`() {
    assertEquals("48s", runElapsed(48))
    assertEquals("6m", runElapsed(6 * 60 + 12))
    assertEquals("1h 5m", runElapsed(3600 + 5 * 60 + 59))
    assertEquals("0s", runElapsed(-3))
  }

  @Test
  fun `no thread gives no run widget`() {
    assertNull(runWidget(null, now))
  }

  @Test
  fun `a thread that waits for a yes or no needs approval, and its turn can be stopped`() {
    assertEquals(RunWidget("Fix paste into composer", "needs approval", Tone.AMBER, stoppable = true), runWidget(thread(state = ThreadState.WAITING), now))
  }

  @Test
  fun `a thread with an open question says question`() {
    assertEquals(RunWidget("Fix paste into composer", "question", Tone.AMBER, stoppable = true), runWidget(thread(state = ThreadState.WAITING).copy(question = true), now))
  }

  @Test
  fun `a working thread says for how long`() {
    val working = thread(state = ThreadState.WORKING).copy(turnStartedAt = now - 6 * 60_000 - 12_000)
    assertEquals(RunWidget("Fix paste into composer", "working · 6m", Tone.GREEN, stoppable = true), runWidget(working, now))
    assertEquals("working · 48s", runWidget(working.copy(turnStartedAt = now - 48_000), now)!!.status)
    assertEquals("working", runWidget(working.copy(turnStartedAt = null), now)!!.status)
  }

  @Test
  fun `a thread whose turn ended is done, also when it was not looked at`() {
    val done = thread().copy(outcome = TurnOutcome.DONE, finishedAt = 50, readAt = 0)
    assertEquals(RunWidget("Fix paste into composer", "done", Tone.DIM, stoppable = false), runWidget(done, now))
  }

  @Test
  fun `a thread that had no message yet is not started`() {
    assertEquals(RunWidget("New thread", "not started", Tone.DIM, stoppable = false), runWidget(thread(title = "New thread").copy(sessionId = null), now))
  }

  @Test
  fun `a turn that a limit ended says limited until the limit resets`() {
    val limited = thread().copy(outcome = TurnOutcome.LIMITED, finishedAt = 50, limitedUntil = now / 1000 + 600)
    assertEquals(RunWidget("Fix paste into composer", "limited", Tone.DIM, stoppable = false), runWidget(limited, now))
  }

  @Test
  fun `a failed turn says failed`() {
    assertEquals(RunWidget("Fix paste into composer", "failed", Tone.DIM, stoppable = false), runWidget(thread().copy(outcome = TurnOutcome.FAILED, finishedAt = 50), now))
  }

  @Test
  fun `a stopped turn and a settled thread say so`() {
    assertEquals("stopped", runWidget(thread().copy(outcome = TurnOutcome.STOPPED, finishedAt = 50), now)!!.status)
    assertEquals(RunWidget("Fix paste into composer", "settled", Tone.DIM, stoppable = false), runWidget(thread(state = ThreadState.SETTLED), now))
  }

  @Test
  fun `the popup lists the threads that need the user, then the ones that work`() {
    val threads = listOf(
      thread("W", ThreadState.WORKING, "Worktree cleanup").copy(turnStartedAt = now - 360_000),
      thread("I", ThreadState.IDLE, "Idle"),
      thread("A", ThreadState.WAITING, "Fix paste into composer"),
      thread("F", ThreadState.IDLE, "Broken").copy(outcome = TurnOutcome.FAILED, finishedAt = 50, readAt = 0),
      thread("S", ThreadState.SETTLED, "Old"),
    )
    assertEquals(
      listOf(
        RunRow("A", "Fix paste into composer", "needs approval", Tone.AMBER),
        RunRow("F", "Broken", "failed", Tone.AMBER),
        RunRow("W", "Worktree cleanup", "working · 6m", Tone.GREEN),
      ),
      runMenu(threads, now),
    )
    assertEquals(emptyList<RunRow>(), runMenu(listOf(thread("I"), thread("S", ThreadState.SETTLED)), now))
  }

  @Test
  fun `what the windows know is used for the bar only while it is about the thread that is selected`() {
    val state = panel(head = "main")
    assertEquals(state, panelFor(state, "A"))
    // Another thread was selected a moment ago, or the last tab closed: the branch of the thread before is not shown.
    assertNull(panelFor(state, "B"))
    assertNull(panelFor(state, null))
    assertNull(panelFor(null, "A"))
  }

  @Test
  fun `a long title is cut in the run widget, so the bar keeps its other parts`() {
    assertEquals("Fix paste into composer", barTitle("Fix paste into composer"))
    val long = barTitle("Find out why pasting an image into the composer does nothing and fix it")
    assertEquals("Find out why pasting an image into the…", long)
    assertEquals(true, long.length <= 40)
    assertEquals("one line", barTitle("one\nline"))
  }

  @Test
  fun `a thread whose background subagent runs says working with no time, and has no turn to stop`() {
    val behind = thread(title = "Build the parser").copy(outcome = TurnOutcome.DONE, finishedAt = 50, readAt = 0, live = j3.threads.LiveCounts(subagents = 1))
    assertEquals(RunWidget("Build the parser", "working", Tone.GREEN, stoppable = false), runWidget(behind, now))
    // In the popup once, as a thread that works.
    assertEquals(listOf(RunRow("A", "Build the parser", "working", Tone.GREEN)), runMenu(listOf(behind, thread("I", ThreadState.IDLE, "Idle")), now))
    // #79: a failure was told at the reply's end; while its work runs the thread is working, and then failed, in amber.
    val failed = behind.copy(outcome = TurnOutcome.FAILED)
    assertEquals(listOf(RunRow("A", "Build the parser", "working", Tone.GREEN)), runMenu(listOf(failed), now))
    assertEquals(listOf(RunRow("A", "Build the parser", "failed", Tone.AMBER)), runMenu(listOf(failed.copy(live = j3.threads.LiveCounts())), now))
    assertEquals(emptyList<RunRow>(), runMenu(listOf(behind.copy(live = j3.threads.LiveCounts(subagents = 0))), now))
  }

  @Test
  fun `the title keeps whole emoji at both character and pixel limits`() {
    assertEquals("x".repeat(38) + "…", barTitle("x".repeat(38) + "🚀 and more"))
    assertEquals(BarText("a…", "working"), fitBarText("a🚀bc", "working", 10, 7, 1, String::length))
    assertEquals(BarText("a🚀…", "working"), fitBarText("a🚀bc", "working", 12, 7, 1, String::length))
    assertEquals(BarText("", ""), fitBarText("Title", "working", 0, 7, 1, String::length))
  }

  @Test
  fun `the live button keeps an accessible name and a single action for Enter and Space`() {
    SwingUtilities.invokeAndWait {
      var presses = 0
      val button = BarButton(outlined = true) { presses++ }
      val title = "Review the changes in the browser before release"
      button.showRun(RunWidget(title, "needs approval", Tone.AMBER, true))
      val accessible = button.accessibleContext
      assertEquals(AccessibleRole.PUSH_BUTTON, accessible.accessibleRole)
      assertEquals("$title, needs approval", accessible.accessibleName)
      assertEquals(1, accessible.accessibleAction.accessibleActionCount)
      for (key in listOf(KeyEvent.VK_ENTER, KeyEvent.VK_SPACE)) {
        for (released in listOf(false, true)) {
          val binding = button.inputMap.get(KeyStroke.getKeyStroke(key, 0, released))
          val action = checkNotNull(button.actionMap.get(binding))
          action.actionPerformed(ActionEvent(button, ActionEvent.ACTION_PERFORMED, ""))
        }
      }
      assertEquals(2, presses)
      button.isEnabled = false
      button.doClick(0)
      assertEquals(2, presses)
    }
  }

  @Test
  fun `New thread releases space for the pill and restores its label on resize`() {
    SwingUtilities.invokeAndWait {
      val root = javax.swing.JRootPane()
      val fonts = KitSwingType(Font(Font.DIALOG, Font.PLAIN, px(13)))
      val button = BarButton(false, { false }, { fonts }) {}.apply {
        icon = StopMark { false }
        words = "New thread"
        note = "⌘N"
        getAccessibleContext().accessibleName = words
      }
      root.contentPane.add(button)
      root.setSize(px(1280), px(40))
      val wide = button.preferredSize
      root.setSize(px(640), px(40))
      assertEquals(button.minimumSize, button.preferredSize)
      assertEquals(BarText("", ""), button.shownText(wide.width))
      assertEquals("New thread", button.accessibleContext.accessibleName)
      root.setSize(px(1280), px(40))
      assertEquals(wide, button.preferredSize)
      assertEquals(BarText("New thread", "⌘N"), button.shownText(wide.width))
    }
  }

  @Test
  fun newThreadHoverHasEvenInsets() {
    SwingUtilities.invokeAndWait {
      val errors = mutableListOf<String>()
      for (base in listOf(13, 18)) for (dark in listOf(false, true)) for (fractional in listOf(false, true)) {
        val fonts = KitSwingType(Font(Font.DIALOG, Font.PLAIN, px(base)))
        val button = BarButton(false, { dark }, { fonts }) {}.apply {
          icon = j3.ui.windows.J3Icons.NewThread
          words = "New thread"
          note = "⌘N"
          model.isRollover = true
          size = preferredSize
        }
        val image = BufferedImage(button.width, button.height, BufferedImage.TYPE_INT_ARGB)
        val ground = swingColor(KitColor.SurfaceControl, dark)
        fun isInk(rgb: Int) = (rgb ushr 24) == 255 && kotlin.math.abs((rgb and 255) - ground.blue) > 12
        val contentWidth: Int
        val iconInset: Int
        val g = image.createGraphics()
        try {
          g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS,
                             if (fractional) java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON
                             else java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_OFF)
          g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
          // Compare layout padding. The SVG has transparent edges and the final N's
          // side bearing varies with the installed font and the active look and feel.
          val icon = com.intellij.openapi.util.IconLoader.getDarkIcon(button.icon, dark)
          contentWidth = icon.iconWidth + 2 * px(KitSpace.s1_5) +
            g.getFontMetrics(fonts.body).stringWidth(button.words) + g.getFontMetrics(fonts.secondary).stringWidth(button.note)
          val sample = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
          val sg = sample.createGraphics()
          try {
            sg.color = ground
            sg.fillRect(0, 0, sample.width, sample.height)
            icon.paintIcon(button, sg, 0, 0)
          }
          finally { sg.dispose() }
          iconInset = (0 until sample.width).first { x -> (0 until sample.height).any { y -> isInk(sample.getRGB(x, y)) } }
          button.paint(g)
        }
        finally { g.dispose() }
        val middle = image.height / 2
        val edges = (0 until image.width).filter { image.getRGB(it, middle) ushr 24 > 128 }
        val ink = edges.filter { x ->
          (px(KitSpace.s1) until image.height - px(KitSpace.s1)).any { y ->
            isInk(image.getRGB(x, y))
          }
        }
        assertEquals(image.width, edges.size)
        val left = ink.first() - edges.first() - iconInset
        val right = edges.size - left - contentWidth
        assertTrue(ink.last() >= left + contentWidth - fonts.secondary.size, "Shortcut must be visible")
        val name = "new-thread-$base-$dark-$fractional"
        if (System.getenv("J3_TITLE_SHOTS") == "1") {
          val dir = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve("title")
          Files.createDirectories(dir)
          ImageIO.write(image, "png", dir.resolve("$name.png").toFile())
        }
        if (left < px(KitSpace.s1) || kotlin.math.abs(left - right) > 1) errors += "$name left=$left right=$right"
      }
      assertTrue(errors.isEmpty(), errors.joinToString())
    }
  }

  @Test
  fun `the narrow live pill retains its status and repaints when the header changes theme`() {
    SwingUtilities.invokeAndWait {
      for (base in listOf(13, 18)) {
        var dark = false
        val fonts = KitSwingType(Font(Font.DIALOG, Font.PLAIN, px(base)))
        val button = BarButton(true, { dark }, { fonts }) {}.apply { chevron = true }
        val stop = StopMark { dark }
        val title = "Design review of the chat and composer in a narrow tab"
        val status = "working · 6m"
        button.showRun(RunWidget(title, status, Tone.GREEN, true))
        assertTrue(button.minimumSize.width < button.preferredSize.width)
        assertEquals(px(fonts.sizes.controlH), button.preferredSize.height)
        assertEquals(status, button.shownText(button.minimumSize.width).note)
        assertEquals(BarText(barTitle(title), status), button.shownText(button.preferredSize.width))
        val wide = button.preferredSize.width
        for (night in listOf(false, true)) {
          dark = night
          for (narrow in listOf(false, true)) {
            val width = if (narrow) minOf(wide, button.minimumSize.width + px(40)) else wide
            val shown = button.shownText(width)
            assertEquals(status, shown.note)
            if (narrow) assertTrue(shown.title.endsWith("…"))
            val h = px(fonts.sizes.headerH)
            val inset = px(KitSpace.s3)
            val stopX = inset + width + px(KitSpace.s2)
            val image = BufferedImage(stopX + stop.iconWidth + inset, h, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
              graphics.color = swingColor(KitColor.SurfaceFrame, dark)
              graphics.fillRect(0, 0, image.width, h)
              button.setSize(width, h)
              val area = graphics.create(inset, 0, width, h)
              try { button.paint(area) }
              finally { area.dispose() }
              stop.paintIcon(button, graphics, stopX, (h - stop.iconHeight) / 2)
            }
            finally { graphics.dispose() }
            val dotX = inset + px(KitSpace.s3) + px(fonts.sizes.dot) / 2
            assertEquals(swingColor(KitColor.Success, dark).rgb, image.getRGB(dotX, h / 2))
            assertEquals(swingColor(KitColor.Danger, dark).rgb, image.getRGB(stopX + stop.iconWidth / 2, h / 2))
            if (System.getenv("J3_TITLE_SHOTS") == "1") {
              val root = Path.of(System.getenv("TEST_UNDECLARED_OUTPUTS_DIR") ?: "/tmp/j3-48-preview").resolve("title")
              Files.createDirectories(root)
              val name = "${if (dark) "dark" else "light"}-$base-${if (narrow) "narrow" else "wide"}.png"
              assertTrue(ImageIO.write(image, "png", root.resolve(name).toFile()))
            }
          }
        }
      }
    }
  }
}
