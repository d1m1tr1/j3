package j3.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import j3.artifacts.ArtifactKind
import j3.artifacts.ArtifactRow
import j3.ui.kit.IslandTab
import j3.ui.kit.Kit
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.OverflowIslandTabs
import j3.ui.kit.Segmented
import java.nio.file.InvalidPathException
import java.nio.file.Path

private const val RECENT_LIMIT = 4

internal enum class FileFilter(val label: String) {
  RECENT("files.recent"), DOCUMENTS("files.documents"), ARTIFACTS("files.artifacts")
}

/** Use the original row for each action. A saved plan can also be a document with a Send menu. */
internal data class ThreadFile(val key: String, val document: DocumentRow?, val artifact: ArtifactRow?) {
  val turn: Int get() = maxOf(document?.turn ?: 0, artifact?.turn ?: 0)

  fun matches(filter: FileFilter): Boolean = when (filter) {
    FileFilter.RECENT -> true
    FileFilter.DOCUMENTS -> document != null || artifact?.kind == ArtifactKind.DOCUMENT
    FileFilter.ARTIFACTS -> artifact != null
  }
}

/** A display key only. Resolve spelling differences without reading the disk or changing the path passed to Open. */
private fun fileKey(folder: String?, path: String): String {
  val name = try {
    val file = Path.of(path)
    (if (folder == null) file else Path.of(folder).resolve(file)).normalize().toString()
  }
  catch (_: InvalidPathException) {
    path
  }
  return "file:$name"
}

internal fun threadFiles(facts: DetailsFacts): List<ThreadFile> {
  val entries = LinkedHashMap<String, ThreadFile>()
  val folder = facts.workspace?.folder
  for (document in facts.documents) {
    val key = fileKey(folder, document.path)
    val old = entries[key]?.document
    if (old == null || old.turn < document.turn) entries[key] = ThreadFile(key, document, null)
  }
  for (artifact in facts.artifacts?.newest.orEmpty()) {
    if (artifact.kind == ArtifactKind.NOTES) continue
    val key = artifact.path?.let { fileKey(folder ?: artifact.folder, it) } ?: "artifact:${artifact.id}"
    val old = entries[key]
    if (old?.artifact == null || old.artifact.turn < artifact.turn) entries[key] = ThreadFile(key, old?.document, artifact)
  }
  return entries.values.sortedByDescending { it.turn }
}

internal fun threadFileCount(facts: DetailsFacts): Int = threadFiles(facts).size

@Composable
private fun FileFilters(options: List<FileFilter>, selected: FileFilter, choose: (FileFilter) -> Unit) {
  val labels = options.map { detailsText(it.label) }
  val measure = rememberTextMeasurer()
  val style = Kit.type.body
  val pick: (Int) -> Unit = { choose(options[it]) }
  val text = labels.sumOf { measure.measure(it, style).size.width }
  val padding = with(LocalDensity.current) {
    labels.size * 2 * S.s2.roundToPx() + (labels.size + 1) * KitSpace.stroke.roundToPx()
  }
  BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = S.s1)) {
    if (text + padding <= constraints.maxWidth) Segmented(labels, options.indexOf(selected), pick, dense = true)
    else OverflowIslandTabs(labels.map { IslandTab(it) }, options.indexOf(selected), pick)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadFilesBody(facts: DetailsFacts, actions: DetailsActions, files: List<ThreadFile> = threadFiles(facts)) {
  if (files.isEmpty()) return
  val options = FileFilter.entries.filter { filter -> files.any { it.matches(filter) } }
  var chosen by remember(facts.threadId, options) { mutableStateOf(FileFilter.RECENT) }
  var expanded by remember(facts.threadId, chosen) { mutableStateOf(false) }
  val rows = files.filter { it.matches(chosen) }
  Column {
    if (options.size > 2) FileFilters(options, chosen) { chosen = it }
    for (row in if (expanded) rows else rows.take(RECENT_LIMIT)) {
      key(row.key) {
        if (chosen != FileFilter.ARTIFACTS && row.document != null) DocumentRowView(row.document, actions)
        else ArtifactRowView(checkNotNull(row.artifact), actions)
      }
    }
    if (rows.size > RECENT_LIMIT || facts.artifacts != null) {
      FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = S.s2, vertical = S.s1),
        horizontalArrangement = Arrangement.spacedBy(S.s4), verticalArrangement = Arrangement.spacedBy(S.s2),
      ) {
        if (rows.size > RECENT_LIMIT) {
          LinkText(detailsText(if (expanded) "files.showLess" else "files.showAll"), small = true) { expanded = !expanded }
        }
        if (facts.artifacts != null) LinkText(ALL_ARTIFACTS, small = true, onClick = actions.allArtifacts)
      }
    }
  }
}
