package j3.talk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FileDiagnosticsTest {
  @TempDir lateinit var home: Path
  private val root get() = home.toRealPath()
  private fun call(path: String, expected: String? = null) = fileDiagnostics(root.toString(), buildJsonObject {
    put("path", path)
    if (expected != null) put("expected_revision", expected)
  }, { it.replace("privateKey", "…") }, attached = { true })

  private fun JsonObject.error() = getValue("isError").jsonPrimitive.boolean
  private fun JsonObject.report(): JsonObject {
    assertFalse(error(), toString())
    val body = getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
    return Json.parseToJsonElement(body).jsonObject
  }

  @Test
  fun locatesUnclosedDelimitersWithoutReturningTextOrFlaggingComments() {
    val file = Files.writeString(root.resolve("code.ts"), "// (\r\n  {\r\n const hidden = '}'")
    val revision = checkNotNull(artifactStamp(root, file)).revision
    val result = call("code.ts", revision).report()
    assertFalse("hidden" in result.toString())
    assertEquals("structure", result.getValue("scope").jsonPrimitive.content)
    assertEquals(revision, result.getValue("revision").jsonPrimitive.content)
    val finding = result.getValue("diagnostics").jsonArray.single().jsonObject
    assertEquals("unclosed_delimiter", finding.getValue("category").jsonPrimitive.content)
    assertEquals(2, finding.getValue("line").jsonPrimitive.int)
    assertEquals(3, finding.getValue("column").jsonPrimitive.int)
    Files.writeString(file, "const hidden = '}' // (")
    assertTrue(call("code.ts", revision).error())
    assertTrue(call("code.ts").report().getValue("diagnostics").jsonArray.isEmpty())
  }

  @Test
  fun capsFindingsAndReportsParserLimits() {
    Files.writeString(root.resolve("code.go"), "package p\n" + "}".repeat(100))
    val result = call("code.go").report()
    assertEquals(20, result.getValue("diagnostics").jsonArray.size)
    assertTrue(result.getValue("partial").jsonPrimitive.boolean)
    Files.writeString(root.resolve("style.css"), ".hidden {")
    val sheet = call("style.css").report().getValue("diagnostics").jsonArray.single().jsonObject
    assertEquals("incomplete_parse", sheet.getValue("category").jsonPrimitive.content)
    assertFalse("line" in sheet)
    Files.writeString(root.resolve("page.html"), "<div>")
    assertEquals("embedded_styles", call("page.html").report().getValue("scope").jsonPrimitive.content)
  }

  @Test
  fun missingParsersNeverImplyACleanFile() {
    Files.writeString(root.resolve("text.txt"), "private text")
    assertEquals("unsupported", call("text.txt").report().getValue("status").jsonPrimitive.content)
    Files.writeString(root.resolve("Code.kt"), "class Broken {")
    val result = call("Code.kt").report()
    assertEquals("unavailable", result.getValue("status").jsonPrimitive.content)
    assertTrue(result.getValue("partial").jsonPrimitive.boolean)
  }

  @Test
  fun checksTheAttachedRepositoryBeforeAndAfterReadingTheOriginalPath() {
    val repository = Files.createDirectory(root.resolve("module")).toString()
    val file = Files.writeString(root.resolve("module/code.go"), "package module")
    val revision = checkNotNull(artifactStamp(root, file)).revision
    val args = buildJsonObject {
      put("path", "module/code.go")
      put("expected_revision", revision)
    }
    fun query(attached: (String) -> Boolean) = fileDiagnostics(root.toString(), args, { it }, repository, attached)
    val result = query { it == repository }.report()
    assertEquals(revision, result.getValue("revision").jsonPrimitive.content)
    assertEquals("module/code.go", result.getValue("path").jsonPrimitive.content)
    assertTrue(query { false }.error())
    var checks = 0
    assertTrue(query { ++checks == 1 }.error())
    assertEquals(2, checks)
    assertTrue(fileDiagnostics(root.toString(), args, { it }, root.resolve("other").toString()) { true }.error())
  }

  @Test
  fun refusesLinksMaskedPathsInvalidArgumentsAndBinaryOrOversizedFiles() {
    val code = Files.writeString(root.resolve("code.ts"), "let x = 0")
    Files.writeString(root.resolve("privateKey.ts"), "secret")
    Files.write(root.resolve("binary.ts"), byteArrayOf(0, 1))
    Files.write(root.resolve("invalid.ts"), byteArrayOf(-1))
    Files.write(root.resolve("large.ts"), ByteArray(1_000_001))
    Files.writeString(root.resolve("bundle.ts"), "x".repeat(5001))
    runCatching { Files.createSymbolicLink(root.resolve("link.ts"), code) }
    runCatching { Files.createSymbolicLink(root.resolve("nested"), root) }
    for (path in listOf("link.ts", "nested/code.ts", "../code.ts", "privateKey.ts", "invalid.ts", "binary.ts", "large.ts", "bundle.ts")) {
      assertTrue(call(path).error(), path)
    }
    assertTrue(call("code.ts", "invalid").error())
    for (args in listOf("""{"path":"code.ts","root":"."}""", """{"path":1}""", """{"path":"code.ts","expected_revision":null}""")) {
      assertTrue(fileDiagnostics(root.toString(), Json.parseToJsonElement(args).jsonObject, { it }, attached = { true }).error())
    }
  }
}
