package j3.browser

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.URISyntaxException

private const val MAX_FAILURES = 40
private val categories = setOf("http", "network", "blocked", "certificate")
private val folders = setOf("assets", "static", "styles", "shared", "public", "css", "js", "scripts", "images", "img", "fonts", "dist", "api")
private val asset = Regex("""[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}\.(?:css|js|mjs|map|html?|woff2?|ttf|otf|svg|png|jpe?g|gif|webp|ico|wasm)""", RegexOption.IGNORE_CASE)
private val sensitive = Regex("""token|secret|password|session|bearer|credential|auth|api[-_]?key|github_pat|gh[pousr]_|sk-|[a-z0-9]{24}|\d{6}""", RegexOption.IGNORE_CASE)

/** Keep common asset directories and short static filenames. Dynamic routes can contain account IDs or credentials. */
private fun resourcePath(url: String?): String? {
  if (url == null || url.length > 8192) return null
  val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
  if (uri.scheme !in setOf("https", "http") || uri.rawAuthority.isNullOrEmpty()) return null
  val path = uri.rawPath ?: return null
  if (path.isEmpty() || path == "/") return "/"
  val segments = path.removePrefix("/").split('/')
  val result = mutableListOf<String>()
  for (part in segments.dropLast(1).take(5)) {
    if (part in folders) result += part
    else if (result.lastOrNull() != "…") result += "…"
  }
  if (segments.size > 6 && result.lastOrNull() != "…") result += "…"
  val file = segments.last()
  if (asset.matches(file) && !sensitive.containsMatchIn(file) && ".." !in file) result += file
  else if (result.lastOrNull() != "…") result += "…"
  return result.joinToString("/", prefix = "/")
}

private fun consoleCategory(message: String?): String {
  val text = message.orEmpty().take(512).lowercase()
  return when {
    "content security policy" in text -> "content_security_policy"
    "cors policy" in text || "cross-origin" in text -> "cross_origin"
    "mixed content" in text -> "mixed_content"
    "referenceerror" in text -> "reference_error"
    "typeerror" in text -> "type_error"
    "syntaxerror" in text -> "syntax_error"
    "rangeerror" in text -> "range_error"
    "failed to load resource" in text -> "resource_load"
    "uncaught" in text -> "exception"
    else -> "error"
  }
}

/** One tab. CEF reports on several threads. Keep only sanitized facts for the current navigation. */
class BrowserDiagnostics {
  private data class Failure(val category: String, val path: String?, val status: Int?)
  private val failures = linkedMapOf<Failure, Int>()
  private val errors = linkedMapOf<String, Int>()
  private var partial = false
  private var enabled = true
  @Volatile var generation = 0L
    private set

  @Synchronized
  fun reset(): Long {
    failures.clear()
    errors.clear()
    partial = false
    return ++generation
  }

  @Synchronized
  fun setEnabled(enabled: Boolean) {
    this.enabled = enabled
    reset()
  }

  @Synchronized
  fun resource(generation: Long, url: String?, status: Int?, category: String) {
    if (!enabled || generation != this.generation || category !in categories) return
    val code = status?.takeIf { it in 400..599 }
    if (category == "http" && code == null) return
    val failure = Failure(category, resourcePath(url), code)
    if (failures.size >= MAX_FAILURES && failure !in failures) {
      partial = true
      return
    }
    failures[failure] = (failures[failure] ?: 0).inc().coerceAtMost(1_000_000)
  }

  @Synchronized
  fun console(generation: Long, message: String?) {
    if (!enabled || generation != this.generation) return
    val category = consoleCategory(message)
    errors[category] = (errors[category] ?: 0).inc().coerceAtMost(1_000_000)
  }

  /** Width and height are CSS pixels. Discard a capture that straddles navigation or Take over. */
  @Synchronized
  fun snapshot(generation: Long, width: Int, height: Int, pageSize: PageSize? = null): String? {
    if (!enabled || generation != this.generation || width <= 0 || height <= 0) return null
    return buildJsonObject {
      put("authority", "context_only")
      putJsonObject("viewport") {
        put("width", width)
        put("height", height)
      }
      pageSize?.let { ps ->
        putJsonObject("pageSize") {
          put("width", ps.width)
          put("height", ps.height)
          ps.preset?.let { put("preset", it.label.lowercase()) }
          put("setBy", if (ps.byAgent) "agent" else "user")
        }
      }
      putJsonArray("resources") {
        for ((failure, count) in failures) addJsonObject {
          put("category", failure.category)
          put("path", failure.path)
          put("status", failure.status)
          put("count", count)
        }
      }
      putJsonArray("console") {
        for ((category, count) in errors) addJsonObject {
          put("category", category)
          put("count", count)
        }
      }
      put("partial", partial)
    }.toString()
  }
}
