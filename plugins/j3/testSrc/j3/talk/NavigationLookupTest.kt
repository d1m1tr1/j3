package j3.talk

import j3.code.CodeIndexService
import j3.code.CodeRoot
import j3.threads.J3Thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executor

class NavigationLookupTest {
  @TempDir lateinit var home: Path

  private fun JsonObject.report(): JsonObject {
    assertFalse(getValue("isError").jsonPrimitive.boolean)
    val body = getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    return Json.parseToJsonElement(body).jsonObject
  }

  private fun JsonObject.field(name: String) = getValue(name).jsonPrimitive.content
  private fun JsonObject.rows() = getValue("results").jsonArray.map { it.jsonObject }

  private val query = """{"query":"Launch"}"""
  private val uses = """{"path":"one.ts","line":1,"column":17}"""

  private fun thread(root: String) = J3Thread("here", "Code", root, "test", null, sessionId = null, createdAt = 1, updatedAt = 1)

  private fun call(
    root: String, args: String, name: String = TOOL_FIND_SYMBOL, attached: () -> CodeIndexService?,
  ) = navigationLookupIn(name, Json.parseToJsonElement(args).jsonObject, { it.replace("hidden", "…") }) {
    attached()?.let { index -> NavigationRoots(thread(root), index, listOf(CodeRoot(root, root, null, null))) { attached() === index } }
  }

  private fun index(vararg roots: String, run: Executor = Executor { it.run() }): CodeIndexService =
    CodeIndexService({ roots.map { CodeRoot(it, it, null, null) } }, { 10L }, run)

  private fun checkout(dir: String, name: String = "one.ts"): String {
    val root = Files.createDirectory(home.resolve(dir)).toRealPath()
    Files.writeString(root.resolve(name), "export function Launch() { return 'private source' }\nLaunch()\n")
    return root.toString()
  }

  @Test fun symbolPositionFeedsUsagesOnlyInsideThisCheckout() {
    val root = checkout("here")
    val other = checkout("there", "other.ts")
    val index = index(root, other)
    index.refresh(other)
    val symbols = call(root, query) { index }.report()
    assertEquals("ready", symbols.field("status"))
    val decl = symbols.rows().single()
    assertEquals("one.ts", decl.field("path"))
    assertEquals("Launch", decl.field("name"))
    assertEquals("1", decl.field("line"))
    assertEquals("17", decl.field("column"))
    val usages = call(root, uses, TOOL_FIND_USAGES) { index }.report()
    val hit = usages.rows().single()
    assertEquals("one.ts", hit.field("path"))
    assertEquals("2", hit.field("line"))
    assertEquals("1", hit.field("column"))
    assertEquals("true", hit.field("certain"))
    for (reply in listOf(symbols, usages)) {
      for (hidden in listOf(root, other, "private source", "other.ts")) assertFalse(hidden in reply.toString())
    }
  }

  @Test fun typeAndItsImplicitReceiverShareAPosition() {
    val root = checkout("here")
    Files.writeString(Path.of(root, "one.ts"), "export class Launch {}\nnew Launch()\n")
    val index = index(root)
    val decl = call(root, query) { index }.report().rows().single()
    val usages = call(root, uses.replace("17", decl.field("column")), TOOL_FIND_USAGES) { index }.report()
    assertEquals("ready", usages.field("status"))
    assertEquals("2", usages.rows().single().field("line"))
  }

  @Test fun refuseStaleDeclarationsAndUsagesBetweenRefreshes() {
    val root = checkout("here")
    val index = index(root)
    index.refresh(root)
    Files.writeString(Path.of(root, "one.ts"), "export function Change() {}\n")
    val symbols = call(root, query) { index }.report()
    assertTrue(symbols.rows().isEmpty())
    assertEquals("true", symbols.field("partial"))
    assertEquals("true", symbols.field("stale"))
    assertEquals("stale", call(root, uses, TOOL_FIND_USAGES) { index }.report().field("status"))
  }

  @Test fun skipMaskedPathsAndNamesAndReportTheLimit() {
    val root = checkout("here")
    Files.writeString(Path.of(root, "hidden.ts"), "export function Launch() {}")
    Files.writeString(Path.of(root, "two.ts"), "export function LaunchMore() {}\nexport function Launchhidden() {}")
    val index = index(root)
    val all = call(root, query) { index }.report()
    assertEquals(2, all.rows().size)
    assertFalse("hidden" in all.toString())
    assertEquals("true", all.field("partial"))
    val limited = call(root, """{"query":"Launch","limit":1}""") { index }.report()
    assertEquals("true", limited.field("truncated"))
    assertEquals("true", limited.field("partial"))
    assertTrue(limited.rows().size <= 1)
  }

  @Test fun aLongNameOfPlainWordsIsFoundAndAKeyIsNot() {
    val root = checkout("here")
    val plain = "LaunchThreadArtifactsServiceConfigurable"
    val key = "LaunchqWeRtYuIoPaSdFgHjKlZxCvBnMqWeRtYu"
    Files.writeString(Path.of(root, "two.ts"), "export function $plain() {}\nexport function $key() {}\n$plain()\n")
    val index = index(root)
    val found = call(root, query) { index }.report()
    assertEquals(setOf("Launch", plain), found.rows().map { it.field("name") }.toSet())
    assertFalse(key in found.toString())
    assertEquals("true", found.field("partial"))
    val uses = call(root, "{\"path\":\"two.ts\",\"line\":1,\"column\":17}", TOOL_FIND_USAGES) { index }.report()
    assertEquals("ready", uses.field("status"))
    assertEquals("3", uses.rows().single().field("line"))
  }

  @Test fun distinguishIndexingUnsupportedAndDetachedRoots() {
    val root = checkout("here")
    val queue = ArrayDeque<Runnable>()
    val index = index(root, run = Executor { queue.addLast(it) })
    assertEquals("indexing", call(root, query) { index }.report().field("status"))
    queue.removeFirst().run()
    val unsupported = call(root, uses.replace("one.ts", "One.kt"), TOOL_FIND_USAGES) { error("unexpected read") }.report()
    assertEquals("unsupported", unsupported.field("status"))
    assertEquals("not_declaration", call(root, uses.replace("17", "2"), TOOL_FIND_USAGES) { index }.report().field("status"))
    var seen = false
    val detached = call(root, query) { if (seen) null else index.also { seen = true } }.report()
    assertEquals("unavailable", detached.field("status"))
    assertTrue(detached.rows().isEmpty())
  }

  @Test fun searchSeveralRepositoriesAndRouteToTheDeepestRoot() {
    val top = home.toRealPath().toString()
    val a = checkout("a")
    val b = checkout("b")
    val nested = checkout("a/inner")
    val unrelated = checkout("other")
    val index = index(a, b, nested, unrelated)
    val roots = listOf(a, b, nested).map { CodeRoot(it, top, null, null) } + CodeRoot(unrelated, unrelated, null, null)
    var moved = false
    val scope = NavigationRoots(thread(top), index, roots) { !moved || it != nested }
    fun search(name: String, args: String) = navigationLookupIn(name, Json.parseToJsonElement(args).jsonObject, { it }) { scope }.report()
    val result = search(TOOL_FIND_SYMBOL, query)
    assertEquals(setOf("a/one.ts", "b/one.ts", "a/inner/one.ts"), result.rows().map { it.field("path") }.toSet())
    assertEquals(nested, scope.ownerOf("a/inner/one.ts"))
    val request = uses.replace("one.ts", "a/inner/one.ts")
    assertEquals("a/inner/one.ts", search(TOOL_FIND_USAGES, request).rows().single().field("path"))
    assertEquals("unavailable", search(TOOL_FIND_USAGES, uses.replace("one.ts", "other/one.ts")).field("status"))
    moved = true
    assertEquals("unavailable", search(TOOL_FIND_USAGES, request).field("status"))
    assertTrue(search(TOOL_FIND_SYMBOL, query).rows().isEmpty())
  }

  @Test fun worktreeRootsExcludeMainAndOtherThreadsAndEnforceTheRootLimit() {
    val top = home.toRealPath().toString()
    val worktree = Files.createDirectory(home.resolve("tree")).toRealPath().toString()
    val repos = (0..CodeIndexService.MAX_ROOTS).map { checkout("tree/r$it") }
    val other = checkout("tree/other")
    val index = index(*repos.toTypedArray())
    val thread = thread(top).copy(worktreePath = worktree)
    val roots = repos.map { CodeRoot(it, top, thread.id, top) } +
                listOf(CodeRoot(top, top, null, null), CodeRoot(other, top, "elsewhere", top))
    val scope = NavigationRoots(thread, index, roots) { true }
    fun search(name: String, args: String) = navigationLookupIn(name, Json.parseToJsonElement(args).jsonObject, { it }) { scope }.report()
    val result = search(TOOL_FIND_SYMBOL, query)
    assertEquals(CodeIndexService.MAX_ROOTS, result.rows().size)
    assertEquals("true", result.field("truncated"))
    assertEquals("true", result.field("partial"))
    val last = "r${CodeIndexService.MAX_ROOTS}/one.ts"
    assertEquals(last, search(TOOL_FIND_USAGES, uses.replace("one.ts", last)).rows().single().field("path"))
  }

  @Test fun rejectInvalidArgumentsBeforeLookingUpTheIndex() {
    val invalid = listOf("{}", """{"query":" "}""", """{"query":"a","limit":"2"}""", """{"query":"a","limit":21}""",
                         """{"query":"a","project":"elsewhere"}""", """{"query":"${"a".repeat(101)}"}""")
    for (args in invalid) assertTrue(call("", args) { error("unexpected read") }.getValue("isError").jsonPrimitive.boolean)
    for (args in listOf(uses.replace("one.ts", "../one.ts"), uses.replace("one.ts", "hidden.ts"), uses.replace("17", "0"),
                        uses.replace("17", "\"17\""), uses.replace("17", "1.5"))) {
      assertTrue(call("", args, TOOL_FIND_USAGES) { error("unexpected read") }.getValue("isError").jsonPrimitive.boolean)
    }
  }
}
