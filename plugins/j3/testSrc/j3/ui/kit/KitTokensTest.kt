package j3.ui.kit

import j3.ui.TEXT_CONTRAST
import j3.ui.contrast
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A file of the user's system in the test resources, parsed: `tokens.json` (the copy) or `tokens-added.json`. */
internal fun kitTokenFile(name: String): JsonObject {
  val text = KitTokensTest::class.java.getResource("/j3/ui/kit/$name")
  assertNotNull(text, "$name is not on the test classpath")
  return Json.parseToJsonElement(text!!.readText()).jsonObject
}

/** `#rrggbb` as `0xRRGGBB`. */
internal fun hex(value: String): Int {
  require(Regex("#[0-9a-fA-F]{6}").matches(value)) { "not a #rrggbb colour: $value" }
  return value.substring(1).toInt(16)
}

/** The colour tokens of a file by name: `dark` and `light` as `0xRRGGBB`; a `{name}` value takes the named token's. */
internal fun colorTokens(file: JsonObject): Map<String, Pair<Int, Int>> {
  val tokens = file["color"]!!.jsonObject["tokens"]!!.jsonArray.map { it.jsonObject }
  val byName = tokens.associateBy { it["name"]!!.jsonPrimitive.content }
  fun resolve(value: JsonElement, seen: Set<String>): Pair<Int, Int> =
    if (value is JsonObject) hex(value["dark"]!!.jsonPrimitive.content) to hex(value["light"]!!.jsonPrimitive.content)
    else {
      val ref = Regex("\\{(.+)}").matchEntire(value.jsonPrimitive.content)?.groupValues?.get(1) ?: error("not a colour: $value")
      require(ref !in seen) { "a loop of references at $ref" }
      resolve(byName[ref]?.get("value") ?: error("no token $ref"), seen + ref)
    }
  return byName.mapValues { (name, token) -> resolve(token["value"]!!, setOf(name)) }
}

/** The tokens of a group of `tokens.json` (`spacing`, `radius`, `size`), name to px. */
internal fun pxTokens(file: JsonObject, group: String): Map<String, Int> =
  file[group]!!.jsonObject["tokens"]!!.jsonArray.associate { token ->
    val value = token.jsonObject["value"]!!.jsonPrimitive.content
    token.jsonObject["name"]!!.jsonPrimitive.content to (Regex("(\\d+)px").matchEntire(value)?.groupValues?.get(1)?.toInt() ?: error("not a px value: $value"))
  }

class KitTokensTest {
  private val user = kitTokenFile("tokens.json")
  private val added = kitTokenFile("tokens-added.json")

  @Test
  fun `every colour token of the user's files is a KitColor with both values, and the kit has no other`() {
    val tokens = colorTokens(user) + colorTokens(added)
    assertTrue(colorTokens(user).keys.intersect(colorTokens(added).keys).isEmpty(), "the added tokens are new names")
    for ((name, values) in tokens) {
      val color = KitColor.entries.firstOrNull { it.cssName == name }
      assertNotNull(color, "no KitColor for $name")
      assertEquals("#%06X / #%06X".format(values.first, values.second), "#%06X / #%06X".format(color!!.dark, color.light), name)
    }
    assertEquals(tokens.keys, KitColor.entries.map { it.cssName }.toSet(), "a KitColor that is in neither file")
    assertEquals(KitColor.entries.size, KitColor.entries.map { it.cssName }.toSet().size)
  }

  @Test
  fun `the focus ring is the accent, as the user's file says`() {
    assertEquals(KitColor.Accent.dark to KitColor.Accent.light, KitColor.FocusRing.dark to KitColor.FocusRing.light)
    assertEquals(0x4573E8, KitColor.FocusRing.of(dark = true))
    assertEquals(0x3574F0, KitColor.FocusRing.of(dark = false))
  }

  @Test
  fun `the names are the user's names in Kotlin`() {
    assertEquals(KitColor.SurfaceFrame, KitColor.entries.first { it.cssName == "surface-frame" })
    assertEquals(KitColor.InkOnSelectionMuted, KitColor.entries.first { it.cssName == "ink-on-selection-muted" })
    assertEquals(KitColor.Project3, KitColor.entries.first { it.cssName == "project-3" })
    assertEquals(KitColor.PrMerged, KitColor.entries.first { it.cssName == "pr-merged" })
    assertEquals(KitColor.DiffRemoved, KitColor.entries.first { it.cssName == "diff-removed" })
  }

  /**
   * The `const val`s of [holder] (a kit object), by Kotlin name. Every one is listed, so an extra one is seen; the
   * Compose compiler's own `$stable` field is not one.
   */
  private fun constants(holder: Class<*>): Map<String, Int> =
    holder.declaredFields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && !it.name.contains('$') }
      .associate { it.name to it.getInt(null) }

  /** The Compose values of a `dp` object in px, by Kotlin name: its getters, whose names Kotlin may mangle after a `-`. */
  private fun dps(holder: Any): Map<String, Int> =
    holder.javaClass.declaredMethods.filter { it.name.startsWith("get") && it.parameterCount == 0 }.associate { getter ->
      getter.name.removePrefix("get").substringBefore('-').replaceFirstChar { it.lowercase() } to (getter.invoke(holder) as Float).toInt()
    }

  /** `s1_5` as the user's `space-1.5`; `card` as `radius-card`. */
  private fun spaceName(name: String) = "space-" + name.removePrefix("s").replace('_', '.')

  @Test
  fun `every space and radius equals the user's file, the kit has no other, and the Compose values are the same`() {
    val spaces = constants(KitSpace::class.java)
    assertEquals(pxTokens(user, "spacing"), spaces.mapKeys { spaceName(it.key) })
    assertEquals(spaces, dps(KitSpace.dp))
    val radii = constants(KitRadius::class.java)
    assertEquals(pxTokens(user, "radius"), radii.mapKeys { "radius-" + it.key })
    assertEquals(radii, dps(KitRadius.dp))
  }

  @Test
  fun `the popup shadow of both themes equals the user's file`() {
    val shadow = user["shadow"]!!.jsonObject["tokens"]!!.jsonArray.single { it.jsonObject["name"]!!.jsonPrimitive.content == "shadow-popup" }.jsonObject["value"]!!.jsonObject
    for (dark in listOf(true, false)) {
      val css = shadow[if (dark) "dark" else "light"]!!.jsonPrimitive.content
      val parts = Regex("""0 (\d+)px (\d+)px rgba\((\d+), (\d+), (\d+), ([\d.]+)\)""").matchEntire(css)
      assertNotNull(parts, css)
      val (y, blur, r, g, b, alpha) = parts!!.destructured
      val kit = KitShadow.of(dark)
      assertEquals(listOf(y.toInt(), blur.toInt()), listOf(kit.y, kit.blur), css)
      assertEquals((r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt(), kit.rgb, css)
      assertEquals(alpha.toDouble(), kit.alphaPercent / 100.0, 1e-9, css)
    }
  }

  @Test
  fun `the hover of the primary button darkens the accent by 8 percent per channel, and its white text reads`() {
    // Ruling 3 of the plan: the primary button darkens on hover, as the platform's own default button does.
    assertEquals(0x3F6AD5, accentHover(0x4573E8))
    assertEquals(0x316BDD, accentHover(0x3574F0))
    for (dark in listOf(true, false)) {
      val hover = accentHover(KitColor.Accent.of(dark))
      assertTrue(contrast(KitColor.InkOnAccent.of(dark), hover) >= TEXT_CONTRAST, "white on #%06X".format(hover))
    }
    assertEquals(0x000000, scaleChannels(0x0A0B0C, 0))
    assertEquals(0xFFFFFF, scaleChannels(0xF0F0F0, 200))
  }

  @Test
  fun `a token for Swing is a colour of both themes with the token's values`() {
    for (token in KitColor.entries) {
      val color = KitSwing.color(token)
      // The colour as it is drawn follows the theme that is on; the dark one is kept beside it.
      assertEquals(if (com.intellij.ui.JBColor.isBright()) token.light else token.dark, color.rgb and 0xFFFFFF, token.cssName)
      assertEquals(token.dark, color.darkVariant.rgb and 0xFFFFFF, token.cssName)
    }
  }
}
