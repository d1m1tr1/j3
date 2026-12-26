package j3.disk

import j3.checkpoints.FolderOps
import j3.checkpoints.NativeFolders.Renamed
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Path

/** [FolderOps] on Windows, below the open folder [root]. */
internal class WindowsFolderOps private constructor(private val disk: WindowsDisk, private val root: Long) : FolderOps {
  private var closed = false

  override fun makeFolder(parent: List<String>, name: String, parentKey: Any?, lastMoment: (() -> Unit)?) = atFolder(parent, parentKey) { folder ->
    newName(entryName(name))
    lastMoment?.invoke()
    disk.close(disk.openEntry(folder, name, 0, Wanted.FOLDER, way = MAKE_NEW, options = ONLY_FOLDER).handle)
  }

  override fun makeLink(parent: List<String>, name: String, target: String, parentKey: Any?, lastMoment: (() -> Unit)?) = atFolder(parent, parentKey) { folder ->
    newName(entryName(name))
    if (target.isEmpty() || '\u0000' in target) throw IOException("$name names a place that no link can name")
    lastMoment?.invoke()
    // A path inside a repository has slashes; Windows does not follow a link that has them.
    val place = target.replace('/', '\\')
    disk.makeLink(folder, name, place)
    val made = disk.withEntry(folder, name, 0, Wanted.ANYTHING) { it.facts.isLink && disk.linkText(it.handle) == place }
    if (!made) throw IOException("$name is not the link that was made")
  }

  override fun isFolder(parent: List<String>, key: Any?): Boolean = try {
    key != null && !closed && atFolder(parent, key) { true }
  }
  catch (_: IOException) {
    false
  }

  override fun readLink(parent: List<String>, name: String, parentKey: Any?): String = atFolder(parent, parentKey) { folder ->
    disk.withEntry(folder, entryName(name), 0, Wanted.ANYTHING) {
      if (!it.facts.isLink) throw java.nio.file.NotLinkException(name)
      disk.linkText(it.handle)
    }
  }

  /** Windows has no such mode: a file takes its rights from its folder, and whether it is a program from its name. The file is looked at all the same. */
  override fun setMode(parent: List<String>, name: String, parentKey: Any?, mode: Int, key: Any?) = atFolder(parent, parentKey) { folder ->
    disk.withEntry(folder, entryName(name), 0, Wanted.ANYTHING) {
      if (it.facts.isLink || key == null || it.facts.key != key) throw IOException("$name is not the file it was")
    }
  }

  /** Runs [act] with the folder that [parent] leads to, each opened in the one above it and no link followed, when it is the folder [parentKey] names. */
  private fun <T> atFolder(parent: List<String>, parentKey: Any?, act: (Long) -> T): T {
    if (closed) throw IOException("the folder is not held any more")
    var folder = root
    try {
      for (part in parent) {
        val next = disk.openEntry(folder, entryName(part), CAN_READ, Wanted.FOLDER, content = true).handle
        if (folder != root) disk.close(folder)
        folder = next
      }
      if (parentKey == null || disk.facts(folder).key != parentKey) throw IOException("${parent.joinToString("/").ifEmpty { "the folder" }} is not the folder it was")
      return act(folder)
    }
    finally {
      if (folder != root) disk.close(folder)
    }
  }

  override fun close() {
    if (closed) return
    closed = true
    disk.close(root)
  }

  companion object {
    /** Holds [root] open when it is the folder that [rootKey] names. */
    fun open(disk: WindowsDisk, root: Path, rootKey: Any): WindowsFolderOps = WindowsFolderOps(disk, openKnown(disk, root, rootKey))

    /** As [j3.checkpoints.NativeFolders.renameExclusive]. */
    fun renameExclusive(
      disk: WindowsDisk, fromFolder: Path, fromKey: Any?, fromName: String, toFolder: Path, toKey: Any?, toName: String, lastMoment: (() -> Unit)?,
    ): Renamed {
      entryName(fromName)
      newName(entryName(toName))
      val from = openKnown(disk, fromFolder, fromKey)
      try {
        val to = openKnown(disk, toFolder, toKey)
        try {
          lastMoment?.invoke()
          disk.withEntry(from, fromName, CAN_DELETE, Wanted.ANYTHING) { disk.rename(it.handle, to, toName, replace = false) }
          return Renamed.DONE
        }
        catch (_: AtomicMoveNotSupportedException) {
          return Renamed.OTHER_DISK
        }
        finally {
          disk.close(to)
        }
      }
      finally {
        disk.close(from)
      }
    }

    /** Opens [folder], a link in its last place not followed, only when it is the folder that [key] names. */
    private fun openKnown(disk: WindowsDisk, folder: Path, key: Any?): Long {
      val opened = openPath(disk, folder, CAN_READ, Wanted.FOLDER, follow = false, content = true)
      if (key != null && opened.facts.key == key) return opened.handle
      disk.close(opened.handle)
      throw IOException("${folder.fileName ?: folder} is not the folder it was")
    }
  }
}
