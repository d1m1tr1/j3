package j3.dev

import com.intellij.openapi.application.EDT
import j3.ui.MotionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * For the dev command `motion-state` (dev home only): what the app reads of motion now, as
 * `reduce=<bool> simplified=<bool> setting=<System|On|Off> allowed=<bool> policy=<bool> ticker=<running> subscribers=<n>`. Run it again after a change of macOS
 * Reduce motion: the line follows within a second. `allowed` is of the one reading on the line; `policy` is what the
 * marks see, which follows it on the UI thread.
 */
internal suspend fun motionState(): String {
  val service = MotionService.getInstance()
  val now = service.system.now
  val setting = j3.settings.J3SettingsService.getInstance().values.value.motion
  return "reduce=${now.reduceMotion} simplified=${now.simplifiedUi} setting=$setting allowed=${j3.ui.kit.motionAllowed(setting, now)} policy=${service.system.allowed.value} " +
    withContext(Dispatchers.EDT) { "ticker=${service.motion.running} subscribers=${service.motion.subscribers}" }
}
