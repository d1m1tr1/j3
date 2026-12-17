package j3.ui.files

import j3.diagram.DiagramResult
import j3.diagram.Drawing
import j3.diagram.FILE_LEFT_OUT
import j3.diagram.FILE_TOO_LARGE
import j3.diagram.TOO_LARGE
import j3.diagram.fileTooLarge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** A mistake may describe newer text than the drawing still on screen. */
data class FileShown(val title: String, val drawing: Drawing?, val line: String?, val red: Boolean)

internal fun openingLayout(saved: DiagramLayout, chars: Int): DiagramLayout =
  if (fileTooLarge(chars)) DiagramLayout.TEXT else saved

internal fun fileShown(texts: Flow<CharSequence>, read: suspend (String) -> DiagramResult): Flow<FileShown> =
  fileShown(texts, EmptyCoroutineContext, read)

/**
 * The delay belongs to the cancellable read. The next edit cancels it immediately, including any layout already
 * underway. Only the settled, bounded snapshot is copied to a string. Each collector keeps its own last drawing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun fileShown(
  texts: Flow<CharSequence>,
  worker: CoroutineContext,
  read: suspend (String) -> DiagramResult,
): Flow<FileShown> = flow {
  var last: Drawing? = null
  texts.mapLatest { snapshot ->
    if (fileTooLarge(snapshot.length)) return@mapLatest null
    delay(500)
    val result = withContext(worker) { read(snapshot.toString()) }
    currentCoroutineContext().ensureActive()
    result
  }.buffer(0).collect { result ->
    val shown = when (result) {
      null -> FileShown("Diagram", null, FILE_TOO_LARGE, false)
      is DiagramResult.Drawn -> FileShown(result.title, result.drawing, FILE_LEFT_OUT.takeIf { result.leftOut }, false)
      is DiagramResult.Mistaken -> {
        val suffix = if (last == null) "" else " The drawing is the last one that was read."
        FileShown(result.title ?: "Diagram", last, result.lines.firstOrNull().orEmpty() + suffix, true)
      }
      is DiagramResult.NotDrawn -> FileShown("Diagram", null, result.words, false)
      is DiagramResult.TooLarge -> FileShown(result.title, null, TOO_LARGE, false)
    }
    last = shown.drawing
    emit(shown)
  }
}
