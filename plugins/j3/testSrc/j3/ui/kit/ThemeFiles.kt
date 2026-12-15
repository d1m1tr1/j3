package j3.ui.kit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Theme files read as the platform reads them, for tests: a theme and its `parentTheme` chain, `colors` and `ui`
 * merged child over parent. A `ui` key `A.b` is found as `ui["A"]["b"]` or `ui["A.b"]` (both are flattened to
 * `A.b`), else as the default `ui["*"]["b"]` (the last part of the key). A value is followed through the names of
 * `colors` until a `#hex`. The platform also remaps islands themes at run time: the kit gallery checks the running
 * app, which this stands for.
 */
internal object ThemeFiles {
  /** The theme files by the id a `parentTheme` names, as resources of the test classpath. */
  val BY_ID: Map<String, String> = mapOf(
    "j3 Dark" to "/themes/j3Dark.theme.json",
    "j3 Light" to "/themes/j3Light.theme.json",
    "Islands Dark" to "/themes/islands/ManyIslandsDark.theme.json",
    "Islands Light" to "/themes/islands/ManyIslandsLight.theme.json",
    "High Contrast" to "/themes/islands/HighContrast.theme.json",
    HIGH_CONTRAST_THEME to "/themes/islands/HighContrast.theme.json",
    "ExperimentalDark" to "/themes/expUI/expUI_dark.theme.json",
    "ExperimentalLight" to "/themes/expUI/expUI_light.theme.json",
    "ExperimentalLightWithLightHeader" to "/themes/expUI/expUI_light_with_light_header.theme.json",
    "Darcula" to "/themes/darcula.theme.json",
    "IntelliJ" to "/themes/intellijlaf.theme.json",
  )

  private val json = Json { isLenient = true }

  /** One file of a chain: its resource, its colours and its flattened `ui` keys. */
  class Step(val resource: String, val colors: Map<String, String>, val ui: Map<String, String>)

  /** A theme with its parents, the theme itself first. */
  class Chain(val steps: List<Step>) {
    private val colors: Map<String, String> = steps.reversed().fold(emptyMap()) { merged, step -> merged + step.colors }
    private val ui: Map<String, String> = steps.reversed().fold(emptyMap()) { merged, step -> merged + step.ui }

    /** The raw value of [key] and the `ui` key it was found under: itself, or its `*` default. */
    private fun raw(key: String): Pair<String, String>? {
      ui[key]?.let { return it to key }
      val star = "*." + key.substringAfterLast('.')
      return ui[star]?.let { it to star }
    }

    /** [key] as `0xRRGGBB` (a colour) or a whole number (`Island.arc`), or null when the chain has none. */
    fun value(key: String): Int? {
      var value = raw(key)?.first ?: return null
      val seen = HashSet<String>()
      while (!value.startsWith("#")) {
        value.toIntOrNull()?.let { return it }
        if (!seen.add(value)) return null
        value = colors[value] ?: return null
      }
      return hexOf(value)
    }

    /** Which file set [key], and under which `ui` key and value: for a message that says where a wrong colour comes from. */
    fun origin(key: String): String {
      val (value, under) = raw(key) ?: return "$key: no file of the chain has it"
      val file = steps.firstOrNull { under in it.ui }?.resource
      val colorFile = steps.firstOrNull { value in it.colors }?.resource
      return "$key: found as $under = $value in $file" + (colorFile?.let { ", $value set in $it" } ?: "")
    }
  }

  private fun hexOf(value: String): Int? {
    val digits = value.removePrefix("#")
    return when (digits.length) {
      6 -> digits.toIntOrNull(16)
      8 -> digits.substring(0, 6).toIntOrNull(16)
      else -> null
    }
  }

  private fun flatten(prefix: String, node: JsonObject, into: MutableMap<String, String>) {
    for ((name, value) in node) {
      val key = if (prefix.isEmpty()) name else "$prefix.$name"
      when (value) {
        is JsonObject -> flatten(key, value, into)
        is JsonPrimitive -> into[key] = value.content
        else -> {}
      }
    }
  }

  /** Whether [resource] is on the test classpath. */
  fun exists(resource: String): Boolean = ThemeFiles::class.java.getResource(resource) != null

  /** The chain of the theme file [resource]: it, then each `parentTheme` until one names none. */
  fun chain(resource: String): Chain {
    val steps = ArrayList<Step>()
    var next: String? = resource
    while (next != null) {
      val text = ThemeFiles::class.java.getResource(next)?.readText() ?: error("theme file $next is not on the test classpath")
      val file = json.parseToJsonElement(text).jsonObject
      val colors = (file["colors"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
      val ui = LinkedHashMap<String, String>().also { map -> (file["ui"] as? JsonObject)?.let { flatten("", it, map) } }
      steps.add(Step(next, colors, ui))
      val parent = (file["parentTheme"] as? JsonPrimitive)?.content
      next = parent?.let { BY_ID[it] ?: error("no file for the parent theme $it of $next") }
      require(steps.size < 10) { "a loop of parent themes at $resource" }
    }
    return Chain(steps)
  }

  /** The lookup of the theme file [themeResource]: a key's resolved `0xRRGGBB` (or number), or null. */
  fun resolve(themeResource: String): (String) -> Int? = chain(themeResource)::value
}
