package j3.talk

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import j3.changes.firstBytes
import j3.changes.readInside
import j3.checkpoints.jdkFileSystem
import j3.code.IndexLimits
import j3.code.Lang
import j3.code.Lines
import j3.code.TokKind
import j3.code.go.goTokens
import j3.code.langName
import j3.code.langOf
import j3.code.parserFor
import j3.code.php.phpTokens
import j3.code.rust.rustTokens
import j3.code.skipReason
import j3.code.swift.swiftTokens
import j3.code.ts.tsTokens
import j3.code.vendoredPath
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.concurrent.Callable

private const val MAX_DIAGNOSTICS = 20
private val diagnosticArgs = setOf("path", "expected_revision")
private val diagnosticRevision = Regex("[0-9a-f]{64}")
private val pluginIds = mapOf(Lang.JAVA to "JAVA", Lang.KOTLIN to "kotlin", Lang.PYTHON to "Python")

private data class Finding(val category: String, val offset: Int? = null)

/** Parse a copy of the saved text. Never ask the editor for a document or run an inspection. */
private fun syntax(root: String, path: String, id: String, text: String): List<Finding>? {
  val project = attachedCodeProject(root) ?: return null
  return ReadAction.nonBlocking(Callable<List<Finding>?> {
    if (project.isDisposed) return@Callable null
    val language = Language.findLanguageByID(id) ?: return@Callable null
    if (LanguageParserDefinitions.INSTANCE.forLanguage(language) == null) return@Callable null
    val file = PsiFileFactory.getInstance(project).createFileFromText(path.substringAfterLast('/'), language, text) ?: return@Callable null
    if (!file.language.isKindOf(language)) return@Callable null
    val errors = ArrayList<Finding>()
    file.accept(object : PsiRecursiveElementWalkingVisitor() {
      override fun visitErrorElement(element: PsiErrorElement) {
        errors += Finding("syntax_error", element.textRange.startOffset)
        if (errors.size > MAX_DIAGNOSTICS) stopWalking()
        else super.visitErrorElement(element)
      }
    })
    errors
  }).executeSynchronously()
}

/** Only search for delimiter locations if the parser already reported a broken structure. */
private fun structure(path: String, language: Lang, text: String): List<Finding>? {
  val parser = parserFor(path) ?: return null
  if (!parser.parse(text, path).broken) return emptyList()
  val unknown = listOf(Finding("incomplete_parse"))
  val tokens = when (language) {
    Lang.GO -> goTokens(text)
    Lang.JS, Lang.TS -> tsTokens(text, language == Lang.JS || path.endsWith(".tsx"))
    Lang.SWIFT -> swiftTokens(text)
    Lang.RUST -> rustTokens(text)
    Lang.PHP -> phpTokens(text)
    Lang.CSS, Lang.HTML -> return unknown
    Lang.JAVA, Lang.KOTLIN, Lang.PYTHON -> return null
  }
  val opens = ArrayDeque<Int>()
  val errors = ArrayList<Finding>()
  for (token in tokens) {
    if (token.kind != TokKind.PUNCT || token.end - token.start != 1) continue
    val ch = text[token.start]
    if (ch in "([{") opens.addLast(token.start)
    val close = ")]}".indexOf(ch)
    if (close < 0) continue
    if (opens.isNotEmpty() && text[opens.last()] == "([{"[close]) opens.removeLast()
    else {
      errors += Finding("unexpected_delimiter", token.start)
      if (errors.size > MAX_DIAGNOSTICS) return errors
    }
  }
  for (offset in opens) {
    errors += Finding("unclosed_delimiter", offset)
    if (errors.size > MAX_DIAGNOSTICS) break
  }
  return errors.ifEmpty { unknown }
}

internal fun fileDiagnostics(
  root: String, args: JsonObject, mask: (String) -> String, repository: String = root,
  attached: (String) -> Boolean = { attachedCodeProject(it) != null },
): JsonObject {
  fun invalid() = toolResult("Supply a checkout-relative path and an optional saved revision.", true)
  fun denied() = toolResult("The file is unavailable or changed. Check its path, size and saved revision.", true)
  fun string(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val path = string("path") ?: return invalid()
  if (args.keys.any { it !in diagnosticArgs } || !validCodePath(path) || mask(path) != path || vendoredPath(path)) return invalid()
  val expected = string("expected_revision")
  if ("expected_revision" in args && (expected == null || !diagnosticRevision.matches(expected))) return invalid()
  try {
    val top = jdkFileSystem().getPath(root)
    val file = top.resolve(path)
    val repo = top.fileSystem.getPath(repository)
    if (!repo.startsWith(top) || repo != repo.normalize() || !file.startsWith(repo) || !attached(repository)) return denied()
    val stamp = artifactStamp(top, file) ?: return denied()
    if (expected != null && expected != stamp.revision) return denied()
    val limits = IndexLimits()
    if (stamp.size !in 0..limits.maxFileBytes) return denied()
    val language = langOf(path)
    val plugin = pluginIds[language]
    val scope = when {
      language == null -> "none"
      plugin != null -> "syntax"
      language == Lang.HTML -> "embedded_styles"
      else -> "structure"
    }
    val text = if (language == null) "" else {
      val bytes = readInside(top, path, timeoutMs = 5_000, strict = true, rootIsReal = true) { firstBytes(it, stamp.size.toInt() + 1) }
      if (bytes.size.toLong() != stamp.size) return denied()
      val saved = bytes.decodeToString(throwOnInvalidSequence = true)
      if ('\u0000' in saved || skipReason(path, stamp.size, false, saved, limits) != null) return denied()
      saved.replace("\r\n", "\n").replace('\r', '\n')
    }
    val findings = when {
      language == null -> null
      plugin != null -> syntax(repository, path, plugin, text)
      else -> structure(path, language, text)
    }
    val result = buildJsonObject {
      put("authority", "context_only")
      put("path", path)
      put("revision", stamp.revision)
      put("language", language?.let(::langName))
      put("scope", scope)
      put("status", when {
        language == null -> "unsupported"
        findings == null -> "unavailable"
        else -> "checked"
      })
      put("partial", findings == null || findings.size > MAX_DIAGNOSTICS)
      putJsonArray("diagnostics") {
        if (findings.isNullOrEmpty()) return@putJsonArray
        val lines = Lines(text)
        for (finding in findings.take(MAX_DIAGNOSTICS)) addJsonObject {
          put("category", finding.category)
          finding.offset?.let { offset ->
            put("line", lines.lineOf(offset))
            put("column", offset - text.lastIndexOf('\n', offset - 1))
          }
        }
      }
    }
    return if (artifactStamp(top, file) == stamp && attached(repository)) toolResult(result.toString(), false) else denied()
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    return denied()
  }
}
