package j3.code

import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.random.Random

private const val BIG = 1_000_000

/**
 * Feeds [parse] what no parser may fall over: random bytes, the [samples] cut and damaged at random places, single
 * lines of a megabyte, and nesting tens of thousands deep. Every result must come back without an exception, within
 * [millis], and hold nothing that points outside the text. [pieces] are fragments of the language to shuffle.
 * [prefix] is put before every input: what turns a text into code where a language asks for it (`<?php`).
 */
internal fun torture(parse: (String) -> FileSymbols, samples: List<String>, pieces: List<String>, millis: Long = 5_000, prefix: String = "") {
  val random = Random(20261130)
  val inputs = ArrayList<Pair<String, String>>()
  repeat(150) {
    val bytes = ByteArray(random.nextInt(1, 3_000))
    random.nextBytes(bytes)
    inputs += "random bytes" to String(bytes, Charsets.ISO_8859_1)
    inputs += "random bytes as UTF-8" to String(bytes, Charsets.UTF_8)
  }
  repeat(300) {
    val soup = StringBuilder()
    repeat(random.nextInt(1, 200)) { soup.append(pieces[random.nextInt(pieces.size)]) }
    inputs += "shuffled pieces" to soup.toString()
  }
  for (sample in samples) {
    repeat(40) {
      inputs += "truncated" to sample.substring(0, random.nextInt(sample.length + 1))
      val at = random.nextInt(sample.length + 1)
      inputs += "a piece dropped in" to sample.substring(0, at) + pieces[random.nextInt(pieces.size)] + sample.substring(at)
      val from = random.nextInt(sample.length + 1)
      val to = minOf(sample.length, from + random.nextInt(40))
      inputs += "a stretch cut out" to sample.substring(0, from) + sample.substring(to)
    }
    val oneLine = sample.replace('\n', ' ')
    inputs += "a megabyte on one line" to oneLine.repeat(BIG / maxOf(1, oneLine.length) + 1).take(BIG)
    inputs += "a megabyte of the sample" to sample.repeat(BIG / maxOf(1, sample.length) + 1).take(BIG)
  }
  for (piece in pieces + listOf("x ", "a.", "x,", "(", "{", "[", ")", "}", "\"", "'", "`", "/*", "//", "\\", "<", "$", "\n", " ")) {
    if (piece.isEmpty()) continue
    inputs += "a megabyte of '${piece.take(12)}'" to piece.repeat(BIG / piece.length)
  }
  for (pair in listOf("(" to ")", "{" to "}", "[" to "]", "<" to ">")) {
    inputs += "nested ${pair.first} half a million deep" to pair.first.repeat(BIG / 2) + pair.second.repeat(BIG / 2)
    inputs += "nested x${pair.first} deep" to ("x" + pair.first).repeat(100_000) + pair.second.repeat(100_000)
    inputs += "closers first" to pair.second.repeat(BIG / 2) + pair.first.repeat(BIG / 2)
    inputs += "mixed closers" to "({[".repeat(100_000) + ")]}".repeat(100_000)
  }
  for (piece in pieces) {
    if (piece.isBlank()) continue
    inputs += "a piece nested deep" to (piece + " { ").repeat(30_000)
    inputs += "a piece nested deep and closed" to (piece + " { ").repeat(30_000) + "}".repeat(30_000)
    inputs += "a piece in parentheses deep" to (piece + " ( ").repeat(30_000)
  }

  // Once for the compiler to warm up, so the times below are the parser's.
  for (sample in samples) parse(sample)
  var slowest = 0L
  var slowestName = ""
  for ((name, body) in inputs) {
    val text = prefix + body
    val started = System.nanoTime()
    val found = try {
      parse(text)
    }
    catch (e: Throwable) {
      throw AssertionError("the parser threw on $name (${text.length} characters): $e", e)
    }
    val took = (System.nanoTime() - started) / 1_000_000
    if (took > slowest) {
      slowest = took
      slowestName = name
    }
    assertTrue(took <= millis) { "$name (${text.length} characters) took $took ms" }
    assertTrue(found.decls.size + found.uses.size + found.imports.size <= text.length + 1) { "$name: more names than characters" }
    var last = -1
    for (use in found.uses) {
      assertTrue(use.start >= last && use.start >= 0 && use.start + use.name.length <= text.length) { "$name: a use at ${use.start} out of order or range" }
      assertTrue(use.name.isNotEmpty()) { "$name: a use without a name" }
      last = use.start
    }
    for (decl in found.decls) {
      assertTrue(decl.start >= 0 && decl.start <= text.length && decl.line >= 1 && decl.head.length <= 200 && decl.name.isNotEmpty()) { "$name: a declaration out of range: $decl" }
      val scope = decl.scope
      assertTrue(scope == null || (scope.first >= 0 && scope.last <= text.length)) { "$name: a scope out of range: $decl" }
    }
  }
  println("j3 nav torture: ${inputs.size} inputs, slowest $slowest ms ($slowestName)")
}

/** Text of about [bytes] made of [samples] under ever new names, for measuring speed: `NAME` in a sample becomes a number. */
internal fun synthetic(samples: List<String>, bytes: Int, seed: Int): String {
  val out = StringBuilder(bytes + 4_096)
  var n = seed * 1_000
  while (out.length < bytes) out.append(samples[n % samples.size].replace("NAME", "n${n++}")).append('\n')
  return out.toString()
}
