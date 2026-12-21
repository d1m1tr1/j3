package j3.ui.kit

/** Settings › Appearance › Motion: [SYSTEM] follows macOS and the platform, [ON] always moves, [OFF] never does. */
enum class MotionSetting { SYSTEM, ON, OFF }

/**
 * What the system says about motion: macOS Reduce motion is on ([reduceMotion]), or the platform draws a simple UI
 * ([simplifiedUi]: power save, a remote session, or the registry's `ui.simplified`).
 */
data class SystemSignals(val reduceMotion: Boolean, val simplifiedUi: Boolean)

/** Whether live marks may move (lead's Ruling 3): On is the user's explicit choice and wins over every signal; Off never moves. */
fun motionAllowed(setting: MotionSetting, signals: SystemSignals): Boolean = when (setting) {
  MotionSetting.ON -> true
  MotionSetting.OFF -> false
  MotionSetting.SYSTEM -> !signals.reduceMotion && !signals.simplifiedUi
}
