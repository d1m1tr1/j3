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

/** [shade] for Compose, in the shade of the theme that is on. */
@Deprecated("Kit.colors: the token that the shade becomes (spec 3.8, #48); goes with J3Palette in step 11")
@Composable
fun shadeColor(shade: Shade): Color = Color(shade.argb(JewelTheme.isDark))

/**
 * The colour the theme has under [key], for Compose; [shade] for a theme that does not have the key. Read again each
 * time it is drawn, so it follows a change of theme.
 */
@Deprecated("Kit.colors: the kit bypasses theme keys (spec 3.6, #48); goes in step 11")
@Composable
fun themeColor(key: String, shade: Shade): Color {
  val fallback = com.intellij.ui.JBColor(shade.light, shade.dark)
  return Color(com.intellij.ui.JBColor.namedColor(key, fallback).rgb)
}

/** The colour of a status word, from [J3Palette]; a status that says nothing new is in the theme's dim text. */
@Deprecated("Kit.colors success, warning, danger or inkMuted; on a selected row the word takes ink (spec 3.8, #48); moves in step 1")
@Composable
fun statusColor(status: ThreadStatus): Color = when (status) {
  ThreadStatus.WORKING -> shadeColor(J3Palette.green)
  ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> shadeColor(J3Palette.amber)
  ThreadStatus.DONE_UNREAD -> shadeColor(J3Palette.blue)
  ThreadStatus.FAILED, ThreadStatus.LIMITED -> shadeColor(J3Palette.red)
  ThreadStatus.IDLE, ThreadStatus.SETTLED -> JewelTheme.globalColors.text.info
}

/**
 * The shade of the state word of a subagent in [status], or null for the dim text of the theme. The shades are the
 * ones of the state words of a row, so they read at 4.5 to 1 on the plain, the hover and the selection ground.
 */
fun subagentWordShade(status: ThreadStatus): Shade? = when (status) {
  ThreadStatus.WORKING -> J3Palette.stateGreen
  ThreadStatus.APPROVAL, ThreadStatus.QUESTION -> J3Palette.stateAmber
  ThreadStatus.FAILED, ThreadStatus.LIMITED -> J3Palette.stateRed
  ThreadStatus.DONE_UNREAD -> J3Palette.blue
  ThreadStatus.IDLE, ThreadStatus.SETTLED -> null
}
