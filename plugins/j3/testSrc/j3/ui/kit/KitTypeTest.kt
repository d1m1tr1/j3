package j3.ui.kit

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KitTypeTest {
  private val user = kitTokenFile("tokens.json")

  /** The user's text styles by name (`body-strong`), from the groups of `tokens.json`. */
  private fun userStyles(): Map<String, KitStyle> =
    user["type"]!!.jsonObject["groups"]!!.jsonArray.flatMap { group ->
      val mono = group.jsonObject["family"]!!.jsonPrimitive.content == "mono"
      group.jsonObject["styles"]!!.jsonArray.map { it.jsonObject }.map { style ->
        fun px(key: String) = style[key]!!.jsonPrimitive.content.removeSuffix("px").toInt()
        style["name"]!!.jsonPrimitive.content to KitStyle(px("fontSize"), px("lineHeight"), style["fontWeight"]!!.jsonPrimitive.content.toInt(), mono)
      }
    }.toMap()

  private fun named(set: KitTypeSet): Map<String, KitStyle> = mapOf(
    "title" to set.title, "heading" to set.heading, "body" to set.body, "body-strong" to set.bodyStrong,
    "secondary" to set.secondary, "badge" to set.badge, "chat" to set.chat, "chat-strong" to set.chatStrong,
    "code" to set.code, "terminal" to set.terminal,
  )

  @Test
  fun `at 13 every style and every size is the user's`() {
    assertEquals(userStyles(), named(kitType(13)))
    assertEquals(userStyles(), named(kitType()))
    val sizes = pxTokens(user, "size")
    val kit = kitSize(kitType(13))
    assertEquals(
      mapOf("row-1" to kit.row1, "row-2" to kit.row2, "control-h" to kit.controlH, "header-h" to kit.headerH, "icon" to kit.icon, "dot" to kit.dot),
      sizes,
    )
    assertEquals(listOf(24, 40, 28, 40), listOf(kit.row1, kit.row2, kit.controlH, kit.headerH))
  }

  @Test
  fun `the line is rounded up in integers`() {
    assertEquals(18, lineOf(13, 18, 13))
    assertEquals(21, lineOf(15, 18, 13))
    assertEquals(25, lineOf(18, 18, 13))
    assertEquals(19, lineOf(14, 16, 12))
    assertEquals(23, lineOf(17, 16, 12))
  }

  @Test
  fun `at 15 everything is two steps bigger`() {
    val type = kitType(15)
    assertEquals(KitStyle(15, 21, 400), type.body)
    assertEquals(KitStyle(14, 19, 400), type.secondary)
    assertEquals(KitStyle(16, 23, 600), type.heading)
    val size = kitSize(type)
    assertEquals(listOf(27, 46, 31, 43), listOf(size.row1, size.row2, size.controlH, size.headerH))
  }

  @Test
  fun `at 18 the sizes follow the formula of spec 3_4`() {
    val type = kitType(18)
    assertEquals(KitStyle(18, 25, 400), type.body)
    assertEquals(KitStyle(17, 23, 400), type.secondary)
    assertEquals(KitStyle(19, 28, 600), type.heading)
    val size = kitSize(type)
    // The spec's table says 52 and 46 here, but its own formula and its own lines (body 25, secondary 23, heading
    // 28) give 25 + 23 + 6 = 54 and 28 + 20 = 48. The formula is what keeps the lines from clipping: it wins.
    assertEquals(listOf(31, 54, 35, 48), listOf(size.row1, size.row2, size.controlH, size.headerH))
  }

  @Test
  fun `at 10 the floors hold and the sizes stay at their least`() {
    val type = kitType(10)
    assertEquals(11, type.secondary.size)
    assertEquals(10, type.badge.size)
    assertEquals(KitStyle(10, 14, 400), type.body)
    val size = kitSize(type)
    assertEquals(listOf(24, 40, 28, 40), listOf(size.row1, size.row2, size.controlH, size.headerH))
  }

  @Test
  fun `the terminal has its own size and the editor's family`() {
    assertEquals(KitStyle(15, 24, 400, mono = true), kitType(13, terminal = 15).terminal)
    assertEquals(KitStyle(12, 18, 400, mono = true), kitType(13).code)
  }

  @Test
  fun `no row is lower than the lines it holds plus 6, at every base from 10 to 24`() {
    for (base in 10..24) {
      val type = kitType(base)
      val size = kitSize(type)
      assertTrue(size.row1 >= type.body.line + 6, "row1 at $base")
      assertTrue(size.row2 >= type.body.line + type.secondary.line + 6, "row2 at $base")
      assertTrue(size.controlH >= type.body.line + 10, "controlH at $base")
      assertTrue(size.headerH >= type.heading.line + 20, "headerH at $base")
      // Under 12 the floors of secondary (11) and badge (10) hold, above the steps.
      if (base >= 12) assertTrue(type.secondary.size < type.body.size && type.badge.size < type.secondary.size, "steps at $base")
      assertTrue(type.secondary.size >= 11 && type.badge.size >= 10, "floors at $base")
    }
  }
}
