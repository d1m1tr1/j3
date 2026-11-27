package j3.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import j3.ui.chat.MeterLevel
import org.jetbrains.jewel.foundation.theme.JewelTheme

/** The colour of a meter: dim while there is room, amber when it gets high, red when it is nearly full. */
@Composable
fun meterColor(level: MeterLevel): Color = when (level) {
  MeterLevel.NORMAL -> JewelTheme.globalColors.text.info
  MeterLevel.HIGH -> statusColor(ThreadStatus.APPROVAL)
  MeterLevel.FULL -> statusColor(ThreadStatus.FAILED)
}

/** The colour of a status word. The only colours j3 defines itself; everything else comes from the theme. */
@Composable
fun statusColor(status: ThreadStatus): Color {
  val dark = JewelTheme.isDark
  return when (status) {
    ThreadStatus.WORKING -> if (dark) Color(0xFF7EC482) else Color(0xFF2E7D32)
    ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> if (dark) Color(0xFFF2C55C) else Color(0xFF9A6700)
    ThreadStatus.DONE_UNREAD -> if (dark) Color(0xFFA8C4FF) else Color(0xFF2F5BD3)
    ThreadStatus.FAILED, ThreadStatus.LIMITED -> if (dark) Color(0xFFF08A8A) else Color(0xFFC62828)
    ThreadStatus.IDLE, ThreadStatus.SETTLED -> JewelTheme.globalColors.text.info
  }
}
