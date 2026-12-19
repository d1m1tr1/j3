package j3.ui.right

/** The folder that a root shows, however its path ends. What is kept of a tree is kept under it; the choices stay under [FilesRoot.key]. */
val FilesRoot.place: String get() = folder.trimEnd('/').ifEmpty { "/" }

/**
 * The lists of the last folders that were shown, and where the user was in their trees. A folder that the user comes
 * back to is shown at once, and a new list is made behind it. The [most] folders that were shown last are kept, and
 * those on screen whatever their number. Used on the UI thread.
 */
class KeptFolders(private val most: Int = 4) {
  private class Kept(val list: FolderList, val readAt: Long)

  // In the order in which they were last kept.
  private val lists = LinkedHashMap<String, Kept>()
  private val places = LinkedHashMap<String, HashMap<FilesShow, TreePlace>>()

  fun list(place: String): FolderList? = lists[place]?.list

  /** When the list of [place] was read; null when none is kept. */
  fun readAt(place: String): Long? = lists[place]?.readAt

  /** Keeps [list] of [place], read at [readAt]. The folders [shown] on screen are not let go for it. */
  fun keep(place: String, list: FolderList, shown: Set<String>, readAt: Long = 0) {
    lists.remove(place)
    lists[place] = Kept(list, readAt)
    letGo(lists, shown + place)
  }

  /** Where the user was in the tree of [place] while it showed [show]; null when nothing is kept. */
  fun where(place: String, show: FilesShow): TreePlace? = places[place]?.get(show)

  fun keepWhere(place: String, show: FilesShow, at: TreePlace) {
    val of = places.remove(place) ?: HashMap()
    of[show] = at
    places[place] = of
    letGo(places, setOf(place))
  }

  /** The folders that j3 made in each folder, while they are empty: git lists no empty folder. */
  private val madeFolders = HashMap<String, LinkedHashSet<String>>()

  /** j3 made the folder [path] in [place]. */
  fun made(place: String, path: String) {
    madeFolders.getOrPut(place) { LinkedHashSet() } += path
  }

  /**
   * The folders that j3 made in [place] that are still a row of their own: not one that a [listed] file is in, and
   * not one that [emptyOnDisk] says is gone or holds something. What drops out is let go.
   */
  fun madeShown(place: String, listed: List<String>, emptyOnDisk: (String) -> Boolean): Set<String> {
    val made = madeFolders[place] ?: return emptySet()
    made.removeIf { folder -> listed.any { it.startsWith("$folder/") } || !emptyOnDisk(folder) }
    if (made.isEmpty()) madeFolders.remove(place)
    return made.toSet()
  }

  /** Lets go of the folders [gone] that j3 made in [place]: a look found them gone or holding something. Others stay. */
  fun letGoMade(place: String, gone: Set<String>) {
    val made = madeFolders[place] ?: return
    made.removeAll(gone)
    if (made.isEmpty()) madeFolders.remove(place)
  }

  /** The folders that j3 made in [place], as they are kept now. */
  fun madeIn(place: String): Set<String> = madeFolders[place]?.toSet().orEmpty()

  private fun letGo(kept: LinkedHashMap<String, *>, stay: Set<String>) {
    val oldest = kept.keys.iterator()
    while (kept.size > most && oldest.hasNext()) if (oldest.next() !in stay) oldest.remove()
  }
}

/**
 * Which file is to be picked in the tree now. A file is picked when it is opened, and once: what the user does in the
 * tree after that stays. A file whose row is not there yet is waited for, until another row is picked.
 */
class Reveal {
  private var last: Pair<String, String?>? = null
  private var wish: String? = null

  /** A tree with several roots follows only an explicit request for one of them. */
  internal fun target(roots: List<FilesRoot>): FilesRoot? =
    roots.singleOrNull() ?: if (wish == null) null else roots.firstOrNull { it.key == last?.first }

  /**
   * The last opened file of the thread or project [key] is [path]. Returns the file to pick, or null. With
   * [folderChanged] the folder is new on screen, and its last opened file is picked. Another thread in the folder
   * that is there picks nothing: the row that is picked is the folder's.
   */
  fun wanted(key: String, path: String?, folderChanged: Boolean): String? {
    val before = last
    last = key to path
    if (folderChanged || (before != null && before.first == key && before.second != path)) wish = path
    else if (before?.first != key) wish = null
    return wish
  }

  /** The row of [path] is picked. */
  fun done(path: String) {
    if (wish == path) wish = null
  }

  /** [path] of [key] was opened, also when it was the last one before: it is picked again. */
  fun opened(key: String, path: String) {
    last = key to path
    wish = path
  }

  /** The user picked another row. */
  fun ended() {
    wish = null
  }
}
