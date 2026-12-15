package j3.ui.kit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Theme files read as the platform reads them, for tests: a theme and its `parentTheme` chain, `colors` merged
 * child over parent, `ui` applied parent first and in each file's order. A `ui` key `A.b` is found as
 * `ui["A"]["b"]` or `ui["A.b"]` (both are flattened to `A.b`), else as the default `ui["*"]["b"]` (the last part of
 * the key); a later file's `*` default also replaces what an earlier file set for a key with that ending. A value is followed through the names of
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

    /** The `ui` keys as the platform applies them: parent first, each file's entries in order. */
    private val ui: Map<String, Pair<String, String>>
    private val stars: Map<String, String>

    init {
      val concrete = LinkedHashMap<String, Pair<String, String>>()
      val defaults = LinkedHashMap<String, String>()
      for (step in steps.reversed()) {
        for ((key, value) in step.ui) {
          if (key.startsWith("*.")) {
            // A default of a later file is put on every key with that ending that an earlier one set.
            val ending = key.removePrefix("*.")
            defaults[ending] = value
            for (named in concrete.keys.filter { it.substringAfterLast('.') == ending }) concrete[named] = value to key
          }
          else concrete[key] = value to key
        }
      }
      ui = concrete
      stars = defaults
    }

    /** The raw value of [key] and the `ui` key that gave it: itself, or a `*` default. */
    private fun raw(key: String): Pair<String, String>? {
      if (key.startsWith("*.")) return stars[key.removePrefix("*.")]?.let { it to key }
      ui[key]?.let { return it }
      val star = "*." + key.substringAfterLast('.')
      return stars[key.substringAfterLast('.')]?.let { it to star }
    }

    /**
     * [key] as `0xRRGGBB` (a colour) or a whole number (`Island.arc`), or null when the chain has none. A key that is
     * a name of `colors` (`main-window-bg`) and no `ui` key is that colour.
     */
    fun value(key: String): Int? {
      var value = raw(key)?.first ?: (if (key in colors) key else return null)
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
      if (raw(key) == null && key in colors) return "$key: a colour set in ${steps.firstOrNull { key in it.colors }?.resource}"
      val (value, under) = raw(key) ?: return "$key: no file of the chain has it"
      val file = steps.firstOrNull { under in it.ui }?.resource
      val colorFile = steps.firstOrNull { value in it.colors }?.resource
      return "$key: found as $under = $value in $file" + (colorFile?.let { ", $value set in $it" } ?: "")
    }
  }

  /** `#RRGGBB`, or `#RRGGBBAA` when it is opaque, as `0xRRGGBB`; a colour that lets the ground through is none of the kit's. */
  private fun hexOf(value: String): Int? {
    val digits = value.removePrefix("#")
    return when {
      digits.length == 6 -> digits.toIntOrNull(16)
      digits.length == 8 && digits.substring(6).equals("FF", ignoreCase = true) -> digits.substring(0, 6).toIntOrNull(16)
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
