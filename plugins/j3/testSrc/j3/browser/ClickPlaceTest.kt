package j3.browser

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Where an agent's click goes (#105). The page answers as the engine did in the proof: boxes in the view, and "what is there" by a place of the page. */
class ClickPlaceTest {
  private val button = 7
  private val words = 8
  private val cover = 9

  /** A button of 140 by 30 whose corner is at 40, 2000 of a page that is scrolled to [pageX], [pageY]. [on]: what lies on top there. */
  private inner class Page(val pageX: Double = 0.0, val pageY: Double = 1815.0, val on: Int = button, val quads: String? = null, val inside: String = "\"nodeName\":\"SPAN\"", val name: String = "BUTTON") {
    val asked = mutableListOf<String>()
    fun answer(method: String, params: JsonObject): JsonObject {
      asked += method
      fun of(key: String) = (params.getValue(key) as JsonPrimitive).int
      val text = when (method) {
        "DOM.scrollIntoViewIfNeeded" -> "{}"
        "DOM.getContentQuads" -> {
          val (x, y) = 40 - pageX to 2000 - pageY
          """{"quads":${quads ?: "[[$x,$y,${x + 140},$y,${x + 140},${y + 30},$x,${y + 30}]]"}}"""
        }
        "Page.getLayoutMetrics" -> """{"cssVisualViewport":{"pageX":$pageX,"pageY":$pageY,"zoom":1.5}}"""
        "DOM.getNodeForLocation" -> if (of("x") in 40 until 180 && of("y") in 2000 until 2030) """{"backendNodeId":$on}""" else """{"backendNodeId":1}"""
        "DOM.describeNode" -> {
          assertEquals(button, of("backendNodeId"))
          // Without "pierce" the engine leaves out what a component keeps for itself.
          if (params["pierce"] != JsonPrimitive(true)) """{"node":{"backendNodeId":$button,"children":[{"backendNodeId":70},{"backendNodeId":71}]}}"""
          else """{"node":{"backendNodeId":$button,"nodeName":"$name","children":[{"backendNodeId":70},{"backendNodeId":71,$inside,"shadowRoots":[{"backendNodeId":72,"children":[{"backendNodeId":$words}]}]}]}}"""
        }
        else -> error(method)
      }
      return Json.parseToJsonElement(text).jsonObject
    }

    fun place(): ClickPlace? = runBlocking { clickPlace(button) { method, params -> answer(method, params) } }
  }

  @Test
  fun `on a page that is scrolled down and to the side the click is in the view, in every zoom`() {
    assertEquals(ClickPlace(110, 200), Page().place())
    assertEquals(ClickPlace(80, 132), Page(pageX = 30.0, pageY = 1882.67).place())
    assertEquals(ClickPlace(110, 2015), Page(pageY = 0.0).place())
  }

  @Test
  fun `a button whose words are an element of their own is not covered by them`() {
    assertEquals(ClickPlace(110, 200), Page(on = words).place())
  }

  @Test
  fun `another control inside of the element is not pressed in its place`() {
    for (inside in listOf("BUTTON", "A", "INPUT", "SELECT", "TEXTAREA", "SUMMARY", "IFRAME")) assertNull(Page(on = words, inside = "\"nodeName\":\"$inside\"", name = "DIV").place(), inside)
    for (role in listOf("button", "Link", "checkbox", "menuitem", "switch checkbox", "none  link")) assertNull(Page(on = words, inside = "\"nodeName\":\"DIV\",\"attributes\":[\"class\",\"a\",\"role\",\"$role\"]", name = "DIV").place(), role)
    assertNull(Page(on = words, inside = "\"nodeName\":\"DIV\",\"attributes\":[\"contenteditable\",\"\"]", name = "DIV").place())
    assertEquals(ClickPlace(110, 200), Page(on = words, inside = "\"nodeName\":\"svg\",\"attributes\":[\"role\",\"img\"]").place())
    assertEquals(ClickPlace(110, 200), Page(on = words, inside = "\"nodeName\":\"INPUT\"", name = "LABEL").place(), "a label presses its own field")
    for (inside in listOf("A", "BUTTON")) assertNull(Page(on = words, inside = "\"nodeName\":\"$inside\"", name = "LABEL").place(), "$inside in a label is something else")
  }

  @Test
  fun `what really lies on top refuses the click`() {
    assertNull(Page(on = cover).place())
  }

  @Test
  fun `an element without a box gets no click, and nothing more is asked`() {
    for (quads in listOf("[]", "[[1,2]]", "[[null,0,10,0,10,10,0,10]]")) {
      val page = Page(quads = quads)
      assertNull(page.place(), quads)
      assertTrue("DOM.getNodeForLocation" !in page.asked)
    }
  }
}
