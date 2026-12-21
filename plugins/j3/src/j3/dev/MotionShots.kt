package j3.dev

import j3.ui.MotionService

/**
 * For the dev command `motion-state` (dev home only): what the app reads of motion now, as
 * `reduce=<bool> simplified=<bool> setting=<System|On|Off> allowed=<bool>`. Run it again after a change of macOS
 * Reduce motion: the line follows within a second.
 */
internal fun motionState(): String {
  val service = MotionService.getInstance()
  val now = service.system.now
  val setting = j3.settings.J3SettingsService.getInstance().values.value.motion
  return "reduce=${now.reduceMotion} simplified=${now.simplifiedUi} setting=$setting allowed=${service.system.allowed.value}"
}
