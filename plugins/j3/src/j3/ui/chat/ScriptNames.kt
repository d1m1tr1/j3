package j3.ui.chat

/** How much of a first line is read for its shebang. */
private const val SHEBANG_READ = 256

/** The file that stands for the language of an interpreter, by its name without a version. */
private val FILE_OF_INTERPRETER = mapOf(
  "sh" to "a.sh", "bash" to "a.sh", "zsh" to "a.sh", "ksh" to "a.sh", "dash" to "a.sh", "ash" to "a.sh", "fish" to "a.sh",
  "mksh" to "a.sh", "csh" to "a.sh", "tcsh" to "a.sh", "yash" to "a.sh",
  "python" to "a.py", "pypy" to "a.py", "node" to "a.js", "nodejs" to "a.js", "deno" to "a.ts", "bun" to "a.ts", "ts-node" to "a.ts",
  "tsx" to "a.ts", "ruby" to "a.rb", "perl" to "a.pl", "php" to "a.php", "lua" to "a.lua", "luajit" to "a.lua", "groovy" to "a.groovy",
  "make" to "Makefile", "pwsh" to "a.ps1", "rscript" to "a.r", "kotlin" to "a.kts", "swift" to "a.swift",
)

/** A version at the end of an interpreter's name: `python3`, `python3.12`, `lua5.4`. */
private val VERSION = Regex("[0-9][0-9.]*$")

/**
 * The file name that stands for the language of a script whose first line is [firstLine], told by its shebang:
 * `#!/usr/bin/env bash` gives `a.sh`. Through `env`, its flags and its `NAME=value` settings; a name after `env` with
 * a folder in it is no interpreter. Only the first [SHEBANG_READ] characters are read. Null when the line is no
 * shebang, or names an interpreter of no language j3 colours.
 */
fun scriptFile(firstLine: String?): String? {
  if (firstLine == null || !firstLine.startsWith("#!")) return null
  val words = firstLine.take(SHEBANG_READ).removePrefix("#!").trim().split(' ', '\t').filter { it.isNotEmpty() }
  if (words.isEmpty()) return null
  var program = words[0].substringAfterLast('/')
  if (program == "env") {
    // What `env` runs is its first word that is no flag and no setting. Its flags take no value of their own here,
    // but for `-u NAME`, and `-S` only says the rest is split into words, which it already is.
    var at = 1
    while (at < words.size && (words[at].startsWith("-") || words[at].contains('='))) at += if (words[at] == "-u" || words[at] == "--unset") 2 else 1
    // `-S` lets the words be quoted.
    program = words.getOrNull(at)?.removeSurrounding("\"")?.removeSurrounding("'") ?: return null
    if (program.contains('/')) return null
  }
  return FILE_OF_INTERPRETER[program.lowercase().replace(VERSION, "")]
}

/**
 * The file name that stands for the language of a file named [name] when the platform cannot tell it from the name:
 * the names the grammars give as patterns (`Dockerfile.dev`, `Jenkinsfile.prod`, `.env.local`), and a file with no
 * extension, told by its shebang ([firstLine]). Null for any other file: the platform's own name stands.
 */
fun languageFileOf(name: String, firstLine: String?): String? {
  val lower = name.lowercase()
  if ((lower.startsWith("dockerfile.") || lower.startsWith("containerfile.")) && !lower.endsWith(".")) return "Dockerfile"
  if (lower.startsWith("jenkinsfile") && lower.length > "jenkinsfile".length) return "Jenkinsfile"
  if (lower.startsWith(".env.") && lower.length > ".env.".length) return ".env"
  // A name with no extension: no dot, or only the one it begins with.
  if (name.lastIndexOf('.') > 0) return null
  return scriptFile(firstLine)
}

/** The name a side of a diff of the file at [path] is coloured by: its own name, or the one [languageFileOf] gives. */
fun colourName(path: String, firstLine: String?): String {
  val name = j3.ui.diff.highlightAs(path)
  if (name.isEmpty()) return name
  return languageFileOf(name, firstLine) ?: name
}

/** The first line of [text], without what ends it, and no longer than a shebang is read. */
fun firstLineOf(text: CharSequence): String {
  var end = 0
  while (end < text.length && end < SHEBANG_READ && text[end] != '\n' && text[end] != '\r') end++
  return text.subSequence(0, end).toString()
}

/**
 * The file name a code block is coloured by: the one its [fence] word names, or, for a fence with no word, the one
 * the shebang of its [code] names. A fence with a word that names nothing (`console`) stays plain.
 */
fun blockFile(fence: String, code: String): String? {
  languageFor(fence)?.let { return it }
  if (fence.isNotBlank()) return null
  return scriptFile(firstLineOf(code))
}

/** What the head of a block says its language is: as [languageLabel], and for a block told by its shebang, that language. */
fun blockLabel(fence: String, code: String): String {
  if (fence.isNotBlank()) return languageLabel(fence)
  val file = blockFile(fence, code) ?: return languageLabel(fence)
  return fileLabel(file) ?: "Text"
}
