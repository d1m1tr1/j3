package j3.ui.chat

import j3.diagram.DiagramLanguage
import j3.diagram.DiagramResult
import j3.diagram.Measure
import j3.diagram.Stop
import j3.diagram.TEXT_MAX
import j3.diagram.readDiagram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.awt.Font
import java.awt.font.FontRenderContext
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class DiagramKey(val language: DiagramLanguage, val code: String, val font: String, val dark: Boolean = false)

/** Keep the last [cap] results in order of use. */
class DiagramStore(private val cap: Int = 64) {
  private val entries = LinkedHashMap<DiagramKey, DiagramResult>(64, 0.75f, true)

  @Synchronized
  fun get(key: DiagramKey): DiagramResult? = if (key.code.length > TEXT_MAX) null else entries[key]

  @Synchronized
  fun put(key: DiagramKey, result: DiagramResult) {
    if (key.code.length > TEXT_MAX) return
    entries[key] = result
    if (entries.size > cap) entries.remove(entries.keys.first())
  }
}

/** One layout uses one set of fonts, independent of the screen scale. */
class AwtMeasure(private val family: String) : Measure {
  private val context = FontRenderContext(null, true, true)
  private val fonts = mutableMapOf<Int, Font>()

  override fun width(text: String, size: Int): Float {
    val font = fonts.getOrPut(size) { Font(family, Font.PLAIN, size) }
    return font.getStringBounds(text, context).width.toFloat()
  }
}

const val LAYOUT_LIMIT_MS = 2_000L

internal object Diagrams {
  val store = DiagramStore()
  private val reading = Dispatchers.Default.limitedParallelism(2)

  suspend fun result(
    key: DiagramKey,
    clock: () -> Long = System::nanoTime,
    limitMs: Long = LAYOUT_LIMIT_MS,
    measure: Measure? = null,
  ): DiagramResult {
    store.get(key)?.let { return it }
    val result = when (key.language) {
      DiagramLanguage.MERMAID -> mermaid(key, clock, limitMs, measure)
    }
    coroutineContext.ensureActive()
    store.put(key, result)
    return result
  }

  /** Start the time limit when the worker starts to read, after any wait for a worker. */
  private suspend fun mermaid(key: DiagramKey, clock: () -> Long, limitMs: Long, measure: Measure?): DiagramResult =
    withContext(reading) {
      val start = clock()
      val limit = TimeUnit.MILLISECONDS.toNanos(limitMs)
      val stop = Stop { !isActive || clock() - start >= limit }
      val result = readDiagram(key.code, measure ?: AwtMeasure(key.font), stop)
      if (result is DiagramResult.Drawn && stop.now()) DiagramResult.TooLarge(result.title) else result
    }
}
