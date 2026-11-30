package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextDefinitionsTest {
  private fun matches(word: String, fileName: String, line: String) = definitionPatterns(word, fileName).any { it.containsMatchIn(line) }

  @Test
  fun `definition shapes by language`() {
    assertTrue(matches("save", "a.py", "def save(self):"))
    assertTrue(matches("save", "a.py", "    async def save(self):"))
    assertFalse(matches("save", "a.py", "def save_all(self):"))
    assertFalse(matches("save", "a.py", "x = undef save("))

    assertTrue(matches("Save", "a.go", "func Save(o Order) error {"))
    assertTrue(matches("Save", "a.go", "func (s *Store) Save(o Order) error {"))
    assertTrue(matches("Save", "a.go", "type Save struct {"))
    assertFalse(matches("Save", "a.go", "func SaveAll() {"))
    assertFalse(matches("Save", "a.go", "\ts.Save(o)"))

    assertEquals(emptyList<Regex>(), definitionPatterns("a(b", "x.go"))
    assertEquals(emptyList<Regex>(), definitionPatterns("", "x.go"))
    assertEquals(emptyList<Regex>(), definitionPatterns("a b", "x.go"))

    for (line in listOf("function run() {", "def run():", "fn run() {", "func run() {", "class run {", "const run = 1")) {
      assertTrue(matches("run", "x.unknown", line), line)
    }
    assertFalse(matches("run", "x.unknown", "run()"))
    assertFalse(matches("run", "x.unknown", "function runner() {"))
  }

  @Test
  fun `shapes of the indexed languages`() {
    assertTrue(matches("place", "a.php", "  public function place(Order \$o): void {"))
    assertTrue(matches("Service", "a.php", "final class Service {"))
    assertTrue(matches("LIMIT", "a.php", "  const LIMIT = 5;"))
    assertTrue(matches("Order", "a.ts", "export interface Order { id: string }"))
    assertTrue(matches("place", "a.ts", "  place = async (o: T) => {"))
    assertTrue(matches("main", "a.js", "export default function main() {}"))
    assertTrue(matches("Id", "a.ts", "type Id = string"))
    assertTrue(matches("Max", "a.go", "const Max = 3"))
    assertTrue(matches("a\$b", "a.js", "let a\$b = 1"), "a dollar in a name is not a pattern character")
  }

  @Test
  fun `a long line of blanks does not send a shape into endless retries`() {
    val blanks = " ".repeat(200_000)
    val lines = listOf("function$blanks!", "fun$blanks!", "public$blanks!", "func$blanks!", "def$blanks!", "const$blanks!", "class$blanks!", "fn$blanks!", "let$blanks!")
    for (file in listOf("a.js", "a.ts", "a.php", "a.kt", "a.java", "a.go", "a.py", "a.rs", "a.swift", "a.unknown")) {
      val patterns = definitionPatterns("run", file)
      org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(4), {
        for (line in lines) for (pattern in patterns) assertFalse(pattern.containsMatchIn(line))
      }, file)
    }
  }

  @Test
  fun `a Kotlin extension on a type with arguments`() {
    assertTrue(matches("run", "a.kt", "fun Map<String, Int>.run() {}"))
    assertTrue(matches("run", "a.kt", "private fun <T> List<T>.run(): T ="))
    assertTrue(matches("run", "a.kt", "fun run() {}"))
    assertFalse(matches("run", "a.kt", "fun other() { x.run() }"))
  }

  @Test
  fun `a line over the cap is not searched`() {
    val patterns = definitionPatterns("run", "a.js")
    assertTrue(definesOn("function run() {", patterns))
    assertFalse(definesOn("x = 1", patterns))
    assertFalse(definesOn("function run() {" + " ".repeat(5_000), patterns))
  }
}
