package j3.disk

import j3.update.WindowsFileKey

private const val TAKEN = 0xC0000035.toInt()
private const val MISSING = 0xC0000034.toInt()
private const val DENIED = 0xC0000022.toInt()
private const val FULL = 0xC0000101.toInt()

/**
 * A disk of Windows in memory, for the rules that lie above the system's calls: names without regard to case, links
 * that are opened as links or followed as the open says, and a count of what is open. A handle is never given twice.
 * [top] is the whole path of its [root].
 */
internal class MemoryDisk(private val top: String) : WindowsDisk {
  class Node(val id: Long, val folder: Boolean) {
    val entries = LinkedHashMap<String, Node>()
    var bytes = ByteArray(0)
    var target: String? = null
    var leadsTo: Node? = null
    var tag = 0
    var written = 0L
  }

  private class Handle(val node: Node, val rights: Int, val parent: Node?, val name: String) { var left: Iterator<List<String>>? = null }

  private var ids = 1L
  private var handles = 100L
  private val open = HashMap<Long, Handle>()
  val root = node(folder = true)

  /** How many files and folders are open now. */
  val held: Int get() = open.size

  /** Runs before each open of a name, for what another program does in that moment. */
  var beforeOpen: ((String) -> Unit)? = null

  /** Facts are refused for files with these numbers. */
  val silent = HashSet<Long>()
  var keys = true

  fun node(folder: Boolean) = Node(ids++, folder)
  fun Node.at(name: String): Node? = entries.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
  private fun Node.drop(name: String) = entries.keys.removeIf { it.equals(name, ignoreCase = true) }
  private fun handle(handle: Long) = open[handle] ?: error("the handle $handle is not open")

  private fun whole(path: String): Node? {
    check(path.startsWith(coreName(top))) { "$path is not on this disk" }
    return path.removePrefix(coreName(top)).split('/', '\\').filter { it.isNotEmpty() }.fold(root as Node?) { at, name -> at?.at(name) }
  }

  override fun open(from: Long?, name: String, rights: Int, way: Int, options: Int): Long {
    beforeOpen?.invoke(name)
    val parent = from?.let { handle(it).node }
    val there = if (parent == null) whole(name) else if (name.isEmpty()) parent else parent.at(name)
    if (there != null && way == MAKE_NEW) throw windowsProblem(TAKEN, name)
    if (there == null && way == OPEN_THERE) throw windowsProblem(MISSING, name)
    var node = there ?: node(folder = options and ONLY_FOLDER != 0).also { parent!!.entries[name] = it }
    if (options and THE_LINK_ITSELF == 0) node = node.leadsTo ?: node
    val handle = handles++
    open[handle] = Handle(node, rights, parent, name)
    return handle
  }

  override fun close(handle: Long) {
    checkNotNull(open.remove(handle)) { "the handle $handle was closed already" }
  }

  override fun facts(handle: Long): WindowsFacts {
    val node = handle(handle).node
    if (node.id in silent) throw windowsProblem(DENIED, "the file")
    val attributes = (if (node.folder) 0x10 else 0x80) or if (node.tag != 0) 0x400 else 0
    return WindowsFacts(attributes, node.tag, node.bytes.size.toLong(), 1, if (keys) WindowsFileKey(1, node.id, 0) else null, 0, 0, node.written, 0)
  }

  override fun setTimes(handle: Long, made: Long, read: Long, written: Long) {
    check(handle(handle).rights and CAN_WRITE_FACTS != 0)
    if (written != 0L) handle(handle).node.written = written
  }

  override fun names(handle: Long, again: Boolean): List<String>? {
    val held = handle(handle)
    if (again) held.left = (listOf(".", "..") + held.node.entries.keys).chunked(2).iterator()
    return held.left!!.let { if (it.hasNext()) it.next() else null }
  }

  override fun delete(handle: Long) {
    val held = handle(handle)
    check(held.rights and CAN_DELETE != 0)
    if (held.node.entries.isNotEmpty()) throw windowsProblem(FULL, held.name)
    held.parent!!.drop(held.name)
  }

  override fun rename(handle: Long, to: Long, name: String, replace: Boolean) {
    val held = handle(handle)
    check(held.rights and CAN_DELETE != 0)
    val target = handle(to).node
    val there = target.at(name)
    if (there != null && there !== held.node && !replace) throw windowsProblem(TAKEN, name)
    held.parent!!.drop(held.name)
    target.drop(name)
    target.entries[name] = held.node
  }

  override fun read(handle: Long, at: Long, into: ByteArray, count: Int): Int {
    val held = handle(handle)
    check(held.rights and CAN_READ != 0)
    if (at >= held.node.bytes.size) return -1
    // Fewer than asked for, as a disk may do.
    val read = minOf(count, held.node.bytes.size - at.toInt(), 5)
    held.node.bytes.copyInto(into, 0, at.toInt(), at.toInt() + read)
    return read
  }

  override fun write(handle: Long, at: Long?, bytes: ByteArray, count: Int): Int {
    val held = handle(handle)
    check(held.rights and CAN_WRITE != 0)
    val place = (at ?: held.node.bytes.size.toLong()).toInt()
    val written = minOf(count, 7)
    held.node.bytes = held.node.bytes.copyOf(maxOf(held.node.bytes.size, place + written)).also { bytes.copyInto(it, place, 0, written) }
    return written
  }

  override fun cut(handle: Long, size: Long) {
    handle(handle).node.let { it.bytes = it.bytes.copyOf(size.toInt()) }
  }

  override fun linkText(handle: Long): String = handle(handle).node.target ?: throw windowsProblem(DENIED, "the link")

  override fun makeLink(folder: Long, name: String, target: String) {
    val parent = handle(folder).node
    if (parent.at(name) != null) throw windowsProblem(TAKEN, name)
    parent.entries[name] = node(folder = false).also {
      it.tag = 0xA000000C.toInt()
      it.target = target
    }
  }
}
