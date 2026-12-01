package j3.dev

import j3.palette.PaletteItem
import j3.palette.PaletteResults

/** The rows of [results] in counts and kinds: no word of a thread, a file or a setting. */
internal fun paletteRowsSaid(results: PaletteResults): String =
  "threads=${results.threads.count { it is PaletteItem.ThreadItem }}+${results.threads.count { it is PaletteItem.MessageItem }}msg files=${results.files.size} text=${results.text.size} " +
  "actions=${results.actions.count { it is PaletteItem.CommandItem }}+${results.actions.count { it is PaletteItem.SettingItem }}settings"

/**
 * What the dev command `palette` says: [seen] of the window, the rows in counts, which of the threads the command
 * made ([fixtures], by their ids) are among them, and the kind of the selected row. No title, no word of a message.
 */
internal fun paletteDevLine(seen: String, results: PaletteResults, fixtures: List<String>, selected: PaletteItem?): String {
  val rows = results.threads.mapNotNullTo(HashSet()) { (it as? PaletteItem.ThreadItem)?.threadId ?: (it as? PaletteItem.MessageItem)?.threadId }
  return "$seen ${paletteRowsSaid(results)} found=${fixtures.filter { it in rows }} selected=${selected?.key?.substringBefore(':')}"
}
