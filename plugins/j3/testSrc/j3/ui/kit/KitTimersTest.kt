package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * No part of the kit leaves a Swing timer behind when its window closes. A part drawn in a turned layer did (the
 * chevrons, turned by `Modifier.rotate`): the closed scene put a frame on a Swing timer for some ms.
 */
@OptIn(ExperimentalTestApi::class)
class KitTimersTest {
  companion object {
    /** Skia's cleaner thread lives as long as the process: started before the tests, it is no test's leak. */
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      androidx.compose.ui.graphics.ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  /** Whether a Swing timer is pending now. */
  private fun timerPending(): Boolean {
    val queueClass = Class.forName("javax.swing.TimerQueue")
    val shared = queueClass.getMethod("sharedInstance").also { it.isAccessible = true }.invoke(null)
    val queue = com.intellij.util.ReflectionUtil.getField(queueClass, shared, java.util.concurrent.DelayQueue::class.java, "queue")
    return queue.peek() != null
  }

  /** Whether [content], drawn and then closed, leaves a Swing timer pending at once. */
  private fun leavesTimer(content: @Composable () -> Unit): Boolean {
    awaitSwingTimers()
    runComposeUiTest {
      setContent { CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark)) { content() } }
      waitForIdle()
    }
    return timerPending()
  }

  @Test
  fun `the parts with a chevron leave no Swing timer when their window closes`() {
    val left = linkedMapOf(
      "chevron open" to leavesTimer { FoldChevron(true, Kit.colors.ink) },
      "chevron up" to leavesTimer { FoldChevron(true, Kit.colors.ink, up = true) },
      "menu trigger open" to leavesTimer { MenuTrigger("This turn", open = true, onClick = {}) },
      "live pill" to leavesTimer { LivePill("plan.md", "working", {}, {}) },
      "show more" to leavesTimer { ShowMore(3, {}) },
      "tooltip" to leavesTimer { KitTooltip("Stop") { FoldChevron(false, Kit.colors.ink) } },
    )
    assertEquals(emptyList<String>(), left.filterValues { it }.keys.toList())
  }
}
