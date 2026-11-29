package j3.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * How a control is drawn whatever the pointer and the keyboard do: for the states sheet, which draws every state
 * of a control side by side. Null in every window: there a control is drawn as it is.
 */
data class Shown(val hovered: Boolean = false, val focused: Boolean = false)

val LocalShown = compositionLocalOf<Shown?> { null }
