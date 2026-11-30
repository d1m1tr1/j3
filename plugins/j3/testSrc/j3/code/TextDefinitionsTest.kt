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
}
