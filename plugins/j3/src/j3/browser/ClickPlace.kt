package j3.browser

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A place in px of the view, from its corner. The zoom of the page is not in it. */
data class ClickPlace(val x: Int, val y: Int)

private fun JsonObject.number(key: String): Double? = (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
private fun JsonObject.id(): Int? = (get("backendNodeId") as? JsonPrimitive)?.intOrNull

private val CONTROLS = setOf("A", "AREA", "AUDIO", "BUTTON", "EMBED", "IFRAME", "INPUT", "LABEL", "OBJECT", "OPTION", "SELECT", "SUMMARY", "TEXTAREA", "VIDEO")
private val CONTROL_ROLES = setOf(
  "button", "checkbox", "combobox", "link", "listbox", "menuitem", "menuitemcheckbox", "menuitemradio", "option", "radio", "searchbox", "slider", "spinbutton",
  "switch", "tab", "textbox", "treeitem",
)

private fun JsonObject.name(): String = (get("nodeName") as? JsonPrimitive)?.content.orEmpty()

/** Whether a press on this node of the engine does something of its own. The attributes are names and values in turn. */
private fun JsonObject.isControl(): Boolean {
  if (name().uppercase() in CONTROLS) return true
  val attributes = (get("attributes") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.chunked(2).orEmpty()
  return attributes.any { (key, value) ->
    key == "role" && value.lowercase().split(Regex("\\s+")).any { it in CONTROL_ROLES } || key == "contenteditable" && !value.equals("false", ignoreCase = true)
  }
}

/**
 * Whether [id] is a part of this node of the engine that a press takes for the node itself: inside it, also where a component keeps
 * it for itself, with no other control on the way. A label may be pressed on its own field.
 */
private fun JsonObject.holds(id: Int): Boolean {
  val fields = if (name().equals("LABEL", ignoreCase = true)) setOf("INPUT", "SELECT", "TEXTAREA") else emptySet()
  val open = ArrayDeque(listOf(this))
  while (open.isNotEmpty()) {
    val node = open.removeLast()
    if (node !== this && node.name().uppercase() !in fields && node.isControl()) continue
    if (node.id() == id) return true
    for (key in listOf("children", "shadowRoots")) (node[key] as? JsonArray)?.mapNotNullTo(open) { it as? JsonObject }
  }
  return false
}

/**
 * Brings [node] of a page into sight and gives the middle of it, for a click. Null when it has no box, or when another element, or
 * another control inside of it, lies on top there. [ask] sends one command to the engine: it gives boxes in px of the view, and wants a place of the page to say what is there.
 */
suspend fun clickPlace(node: Int, ask: suspend (method: String, params: JsonObject) -> JsonObject): ClickPlace? {
  val target = buildJsonObject { put("backendNodeId", node) }
  ask("DOM.scrollIntoViewIfNeeded", target)
  val quad = (ask("DOM.getContentQuads", target)["quads"] as? JsonArray)?.firstOrNull() as? JsonArray ?: return null
  val corners = quad.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
  if (corners.size != 8 || quad.size != 8) return null
  val place = ClickPlace(corners.filterIndexed { index, _ -> index % 2 == 0 }.average().toInt(), corners.filterIndexed { index, _ -> index % 2 == 1 }.average().toInt())
  val sight = ask("Page.getLayoutMetrics", JsonObject(emptyMap()))["cssVisualViewport"] as? JsonObject ?: return null
  val left = sight.number("pageX") ?: return null
  val top = sight.number("pageY") ?: return null
  val hit = ask("DOM.getNodeForLocation", buildJsonObject {
    put("x", (place.x + left).toInt())
    put("y", (place.y + top).toInt())
  }).id() ?: return null
  if (hit == node) return place
  // The words of a button are often an element of their own, and the engine names the innermost one.
  val inside = ask("DOM.describeNode", buildJsonObject {
    put("backendNodeId", node)
    put("depth", -1)
    put("pierce", true)
  })["node"] as? JsonObject
  return if (inside?.holds(hit) == true) place else null
}
