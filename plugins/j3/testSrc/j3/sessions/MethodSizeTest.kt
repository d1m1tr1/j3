package j3.sessions

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInputStream

/** One method can have 65,535 bytes of code, and the compiler says so only once it is too late (#86). */
class MethodSizeTest {
  /** The bytes of code of each method in the class file [input], the largest first. */
  private fun sizes(input: DataInputStream): List<Pair<String, Int>> {
    input.readInt() // The magic number, then the two halves of the version.
    input.readInt()
    val words = HashMap<Int, String>()
    val constants = input.readUnsignedShort()
    var k = 1
    while (k < constants) {
      when (val tag = input.readUnsignedByte()) {
        1 -> words[k] = input.readUTF()
        3, 4, 9, 10, 11, 12, 17, 18 -> input.skipNBytes(4)
        5, 6 -> { input.skipNBytes(8); k++ } // A long and a double take two places.
        7, 8, 16, 19, 20 -> input.skipNBytes(2)
        15 -> input.skipNBytes(3)
        else -> error("The constant $k has the kind $tag")
      }
      k++
    }
    input.skipNBytes(6) // Access, this class and the one above it.
    input.skipNBytes(2L * input.readUnsignedShort())
    fun members(): List<Pair<String, Int>> = List(input.readUnsignedShort()) {
      input.skipNBytes(2)
      val name = words.getValue(input.readUnsignedShort())
      input.skipNBytes(2)
      var code = 0
      repeat(input.readUnsignedShort()) {
        val attribute = words.getValue(input.readUnsignedShort())
        val length = input.readInt().toLong()
        if (attribute == "Code") {
          input.skipNBytes(4)
          code = input.readInt()
          input.skipNBytes(length - 8)
        }
        else input.skipNBytes(length)
      }
      name to code
    }
    members() // The fields.
    return members().sortedByDescending { it.second }
  }

  @Test
  fun `no method of ThreadSession is above 40,000 bytes`() {
    val file = checkNotNull(ThreadSession::class.java.getResourceAsStream("ThreadSession.class"))
    val largest = DataInputStream(file.buffered()).use(::sizes)
    println("The largest methods of ThreadSession: " + largest.take(12).joinToString { "${it.first} ${it.second}" })
    assertTrue(largest.first().second in 1..40_000, "${largest.first().first} ${largest.first().second}")
  }
}
