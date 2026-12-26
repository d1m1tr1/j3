package j3.agents

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** What an entry of a tar archive is. [OTHER]: a link, a device, or an extension that [TarReader] does not read. */
internal enum class TarKind { FILE, FOLDER, OTHER }

/** One entry of a tar archive: its [name] as it is written there, and whether its owner may run it. [link]: it is a symbolic link, one of [TarKind.OTHER]. */
internal class TarEntry(val name: String, val kind: TarKind, val executable: Boolean, val link: Boolean = false)

/**
 * Reads the entries of a tar archive from [input], one after another ([next]), and the bytes of a file ([copyTo]). It
 * knows files and folders with the names and sizes that the first tar has room for, and the longer names of GNU tar, with
 * which the Linux builds of Node.js are packed: j3 unpacks only archives whose checksum it holds, and refuses what this
 * does not know.
 */
internal class TarReader(private val input: InputStream) : Closeable {
  private val header = ByteArray(BLOCK)

  /** The bytes of the entry that were not read, and those that fill its last block. */
  private var left = 0L
  private var padding = 0L

  /** The next entry; null at the end of the archive. A long name of GNU tar is no entry: it is the name of the one after it. */
  fun next(): TarEntry? {
    val entry = entry(null) ?: return null
    if (header[156] != GNU_LONG_NAME) return entry
    // One that is empty, too long or belongs to nothing stays what it is, an entry that this does not know.
    if (left !in 1..LONGEST_NAME) return entry
    val name = java.io.ByteArrayOutputStream().also(::copyTo).toString(Charsets.UTF_8).substringBefore('\u0000')
    return if (name.isEmpty()) entry else entry(name) ?: entry
  }

  /** The entry of the next header, by the name [long] when one came before it. */
  private fun entry(long: String?): TarEntry? {
    input.skipNBytes(left + padding)
    left = 0
    padding = 0
    val read = input.readNBytes(header, 0, BLOCK)
    if (read == 0 || (read == BLOCK && header.all { it == 0.toByte() })) return null
    if (read < BLOCK) throw IOException("the archive ends in a header")
    if (number(148, 8) != sum()) throw IOException("a header is damaged")
    left = number(124, 12)
    padding = (BLOCK - left % BLOCK) % BLOCK
    val type = header[156].toInt().toChar()
    // The name can go on in a field of its own; the older kind of header has none.
    val prefix = if (text(257, 6) == "ustar") text(345, 155) else ""
    val name = long ?: text(0, 100).let { if (prefix.isEmpty()) it else "$prefix/$it" }
    val kind = when (type) {
      '0', '\u0000' -> if (name.endsWith("/")) TarKind.FOLDER else TarKind.FILE
      '5' -> TarKind.FOLDER
      else -> TarKind.OTHER
    }
    return TarEntry(name, kind, number(100, 8) and OWNER_RUNS != 0L, link = type == '2')
  }

  /** The bytes of the file that [next] gave last. */
  fun copyTo(out: OutputStream) {
    val buffer = ByteArray(1 shl 16)
    while (left > 0) {
      val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
      if (read < 0) throw IOException("the archive ends in a file")
      out.write(buffer, 0, read)
      left -= read
    }
  }

  override fun close(): Unit = input.close()

  private fun text(from: Int, length: Int): String {
    val end = (from until from + length).firstOrNull { header[it] == 0.toByte() } ?: (from + length)
    return String(header, from, end - from, Charsets.UTF_8)
  }

  /** An octal number with blanks around it. A size that does not fit into it is written in another way, which is refused here. */
  private fun number(from: Int, length: Int): Long {
    val digits = text(from, length).trim()
    if (digits.isEmpty()) return 0
    return digits.toLongOrNull(8)?.takeIf { it >= 0 } ?: throw IOException("a number of a header cannot be read")
  }

  /** The sum of the bytes of the header, with blanks in the place of the sum itself. */
  private fun sum(): Long = header.indices.sumOf { (if (it in 148 until 156) ' '.code else header[it].toInt() and 0xFF).toLong() }

  private companion object {
    const val BLOCK = 512
    const val OWNER_RUNS = 64L
    const val GNU_LONG_NAME = 'L'.code.toByte()
    /** More than any path that a system takes. */
    const val LONGEST_NAME = 4096L
  }
}
