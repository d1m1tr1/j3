package j3.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import j3.ui.chat.MeterLevel
import j3.ui.kit.Kit

/** The colour of a meter: dim while there is room, amber when it gets high, red when it is nearly full. */
@Composable
fun meterColor(level: MeterLevel): Color = when (level) {
  MeterLevel.NORMAL -> Kit.colors.inkMuted
  MeterLevel.HIGH -> statusColor(ThreadStatus.APPROVAL)
  MeterLevel.FULL -> statusColor(ThreadStatus.FAILED)
}

/** The colour of a status word on a plain surface. */
@Composable
fun statusColor(status: ThreadStatus): Color = when (status) {
  ThreadStatus.WORKING -> Kit.colors.success
  ThreadStatus.APPROVAL, ThreadStatus.QUESTION, ThreadStatus.CONTINUE -> Kit.colors.warning
  ThreadStatus.DONE_UNREAD -> Kit.colors.link
  ThreadStatus.FAILED, ThreadStatus.LIMITED -> Kit.colors.danger
  ThreadStatus.IDLE, ThreadStatus.SETTLED -> Kit.colors.inkMuted
}
