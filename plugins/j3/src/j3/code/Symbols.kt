package j3.code

/** The languages j3 knows by a file's name. Only some have a parser of j3's own; Java goes through the platform. */
/** [CSS] holds SCSS and Less as well; [HTML] is markup (HTML, Vue and Svelte templates), read only for the classes and ids it names. */
enum class Lang { JAVA, GO, PHP, TS, JS, KOTLIN, PYTHON, RUST, SWIFT, CSS, HTML }

/** The language of a file by its name alone, or null. `.d.ts` and the module forms of TypeScript and JavaScript are theirs. */
fun langOf(fileName: String): Lang? {
  val name = fileName.substringAfterLast('/')
  val dot = name.lastIndexOf('.')
  if (dot <= 0) return null
  return when (name.substring(dot + 1)) {
    "go" -> Lang.GO
    "php" -> Lang.PHP
    "ts", "tsx", "mts", "cts" -> Lang.TS
    "js", "jsx", "mjs", "cjs" -> Lang.JS
    "java" -> Lang.JAVA
    "kt", "kts" -> Lang.KOTLIN
    "py" -> Lang.PYTHON
    "rs" -> Lang.RUST
    "swift" -> Lang.SWIFT
    "css", "scss", "less" -> Lang.CSS
    "html", "htm", "vue", "svelte" -> Lang.HTML
    else -> null
  }
}

/** TypeScript and JavaScript are one family: a name of one is looked for in files of the other. */
internal fun sameFamily(a: Lang?, b: Lang?): Boolean =
  a == b || (a == Lang.TS && b == Lang.JS) || (a == Lang.JS && b == Lang.TS)

enum class SymbolKind { FUNCTION, METHOD, TYPE, INTERFACE, CONSTANT, VARIABLE, FIELD, PARAMETER, IMPORT }

/**
 * One name a file declares. [start] is the offset of the name, [line] its line counted from 1. [owner] is the type a
 * method, field or class constant belongs to. [scope] is the range of offsets in which a local name is seen; null for
 * a name of the file level. [head] is the declaring line, trimmed, at most 200 characters. [type] is the name of the
 * value's type where the file states it (`Store`, `store.Store`), without pointers and type arguments; else null.
 * In TypeScript and JavaScript a value kept from `new X` has `new X` there: X is then a value, not a type's name.
 * For a function it is the type of its result where stated, for a type the one it is made of or extends. What else
 * a type takes its members from (interfaces, traits) are declarations of kind IMPORT owned by it, their [type] the
 * name as written; they are never among the names an index gives. [labels] is what else a language's own rules tell
 * declarations of one name apart by, as its parser writes it (Swift: a function's argument labels, and a mark on a
 * declaration that stands under a build condition); null where the language has no such thing.
 */
data class Decl(
  val name: String,
  val kind: SymbolKind,
  val owner: String?,
  val start: Int,
  val line: Int,
  val scope: IntRange?,
  val exported: Boolean,
  val head: String,
  val type: String? = null,
  val labels: String? = null,
)

/**
 * One name a file uses, at [start]. [member] says the name follows a dot (or the language's like of it); [qualifier]
 * is then the chain of plain names before it (`s`, `this.repo`, `store.Store`), or null when what stands before is not
 * a chain of names (a call's result, an index). [role] is the kind of name the place asks for, where the language's
 * syntax says it (PHP's `new X` asks for a type, `x()` for a function); null where it does not. [labels] are the
 * labels of the arguments a call is written with, where the language tells declarations apart by them (Swift).
 */
data class Use(val name: String, val start: Int, val qualifier: String?, val member: Boolean, val role: SymbolKind? = null, val labels: String? = null)

/** Whether a declaration of [kind] can be what a use that asks for [role] means; a use that asks for nothing takes any. */
internal fun fitsRole(kind: SymbolKind, role: SymbolKind?): Boolean = when (role) {
  null -> true
  SymbolKind.TYPE, SymbolKind.INTERFACE -> kind == SymbolKind.TYPE || kind == SymbolKind.INTERFACE
  else -> kind == role
}

/**
 * One import: where it points ([target], as written), under which [alias], and which [names] it brings (local to
 * imported). [required] says it is a CommonJS `require`, which finds a package's file by other conditions than `import`.
 */
data class Import(val alias: String?, val target: String, val names: Map<String, String>, val start: Int, val required: Boolean = false)

/**
 * What a parser found in one file. [unit] is the language's unit of the file (the Go package, the PHP namespace).
 * [broken] says a brace, a string or a comment is left open, so the file is probably half-written.
 * [uses] are in the order of their offsets. [headings] are what the file's structure shows and no lookup ever finds
 * (Go's package clause): each of kind IMPORT, its [Decl.type] the word the structure shows for it (`package`).
 */
data class FileSymbols(
  val lang: Lang,
  val unit: String?,
  val decls: List<Decl>,
  val uses: List<Use>,
  val imports: List<Import>,
  val broken: Boolean,
  val headings: List<Decl> = emptyList(),
)

/** Turns one file's text into its symbols. Never throws, whatever the text; takes time in proportion to its length. */
fun interface LanguageParser {
  fun parse(text: String, fileName: String): FileSymbols
}

/** A declaration and where it is: the [root] it was asked through and the path [relative] to it. */
data class Target(val root: String, val relative: String, val decl: Decl)

/** The answer to a click. Only [Exact] may be opened without asking. */
sealed interface Resolution {
  data class Exact(val target: Target) : Resolution

  /**
   * The [targets] shown, nearest first; [total] counts those found, which may be more. [byName] says they were found
   * by their name alone, the type of what stands before the name not being known; else they are declarations the
   * language's rules led to. [variants] says the rules know them to be one declaration written once for each build
   * condition (Swift's `#if` branches).
   */
  data class Candidates(val name: String, val targets: List<Target>, val total: Int, val byName: Boolean = false, val variants: Boolean = false) : Resolution

  /** The name is known to be declared in [what], which lies outside every root. */
  data class Outside(val what: String) : Resolution

  data object Nothing : Resolution
}
