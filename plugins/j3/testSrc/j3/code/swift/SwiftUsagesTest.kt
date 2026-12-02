package j3.code.swift

import j3.code.U
import j3.code.indexOfTexts
import j3.code.runUsages
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Usages of the symbols the click table lands on: what is certain clicks back to the symbol, and no use that does is missed. */
class SwiftUsagesTest {
  private val note = "Sources/Core/Note.swift"
  private val status = "Sources/Core/Status.swift"
  private val store = "Sources/Core/Store.swift"
  private val platform = "Sources/Core/Platform.swift"
  private val format = "Sources/Core/Note+Format.swift"
  private val cache = "Sources/Core/Cache.swift"
  private val files = "Sources/Store/FileStore.swift"
  private val main = "Sources/App/main.swift"
  private val views = "Sources/App/Views.swift"
  private val tests = "Tests/CoreTests/NoteTests.swift"
  private val d = "$"

  private val table = listOf(
    U(note, "self.id = id", "id", 4, 2),
    U(note, "= id\n        self.title", "id", 1, 0),
    U(note, "self.init(id: Note.nextID(), title: title)", "init", 1, 0),
    U(note, "self.init(id: Note.nextID(), title: title)", "nextID", 1, 0),
    U(note, "self.init(id: Note.nextID(), title: title)", "Note", 30, 0),
    U(note, "counter += 1", "counter", 2, 0),
    U(note, "title.isEmpty ? \"untitled\"", "title", 9, 2),
    U(note, "\\(shown) (\\(tags.count)", "shown", 1, 0),
    U(note, "\\(shown) (\\(tags.count)", "tags", 3, 0),
    U(note, "Tag.describe(tags.first)", "describe", 1, 0),
    U(note, "Tag.describe(tags.first)", "Tag", 9, 0),
    U(note, "for tag in more { add(tag) }", "add", 2, 0),
    U(note, "add(tag) }", "tag", 1, 0),
    U(note, "return tag.name", "name", 3, 0),
    U(note, "return tag.name", "tag", 1, 0),
    U(status, "case .open: return", "open", 3, 0),
    U(status, "case .batch(let changes)", "batch", 2, 0),
    U(status, "changes.reduce(0)", "changes", 1, 0),
    U(status, "case renamed(id: NoteID, to: String)", "NoteID", 6, 0),
    U(store, "notes.first { ${d}0.title == title }", "notes", 3, 1),
    U(store, "throw StoreError.emptyTitle", "emptyTitle", 2, 0),
    U(store, "log.record(.added(note))", "record", 1, 0),
    U(store, "log.record(.added(note))", "log", 1, 0),
    U(store, ": Store {\n    public private(set)", "Store", 7, 0),
    U(store, "public static let shared = MemoryStore()", "MemoryStore", 5, 0),
    U(store, "{ self.flush() }", "self", 1, 0),
    U(store, "{ self.flush() }", "flush", 1, 0),
    U(platform, "slug(text).replacingOccurrences", "slug", 4, 0),
    U(platform, "with: String(separator))", "separator", 1, 0),
    U(format, "prefix + summary + suffix", "summary", 4, 0),
    U(format, "prefix + summary + suffix", "suffix", 1, 0),
    U(format, "draft ? \" (draft)\"", "draft", 3, 0),
    U(format, "public static let plain = Style()", "Style", 2, 0),
    U(cache, "entries[key] = Entry(value: value)", "Entry", 3, 0),
    U(cache, "= entry(for: key) else", "entry", 1, 0),
    U(cache, "return entry.hits", "hits", 1, 0),
    U(cache, "return entry.hits", "entry", 1, 0),
    U(cache, "for key: Key) -> Entry?", "Key", 4, 0),
    U(cache, "value += step", "value", 2, 0),
    U(cache, "super.init()", "init", 1, 0),
    U(cache, "shape of \\(area())", "area", 1, 0),
    U(cache, "Square(side: side * 2)", "Square", 2, 0),
    U(cache, "side * 2", "side", 4, 0),
    U(files, "fallback: MemoryStore = .shared", "shared", 3, 0),
    U(files, "try write(note)", "write", 1, 0),
    U(files, "report(failure)", "failure", 1, 0),
    U(files, "try fallback.save(note)", "save", 1, 0),
    U(files, "print(error)", "error", 1, 0),
    U(files, "return fallback.find(id: id)", "find", 1, 0),
    U(files, "note.formatted(prefix: \"- \")", "formatted", 2, 0),
    U(files, "case .missing(let id):", "missing", 1, 0),
    U(files, "import Core", "Core", 0, 0),
    U(main, "let store = FileStore()", "FileStore", 1, 0),
    U(main, "note.add(tags: [", "add", 1, 0),
    U(main, "note.add(Tag(name: \"home\"))", "note", 4, 0),
    U(main, "try store.save(note)", "save", 1, 0),
    U(main, "store.find(title: \"First\")", "find", 1, 0),
    U(main, "print(status.label)", "label", 1, 0),
    U(main, "return added.title", "added", 1, 0),
    U(main, "inner.map { describe(${d}0) }", "describe", 1, 0),
    U(main, "slug(\"Hello World\", separator: \"-\")", "slug", 1, 0),
    U(main, "Banner(text: shout)", "Banner", 1, 0),
    U(main, "banner.show()", "show", 1, 0),
    U(main, "Kit.log(\"started\")", "log", 2, 0),
    U(main, "Kit.log(\"started\")", "Kit", 1, 0),
    U(views, "Text(title)", "title", 1, 2),
    U(views, "if expanded {", "expanded", 2, 0),
    U(views, "onOpen(note)", "onOpen", 1, 0),
    U(views, "refresh()\n", "refresh", 2, 0),
    U(views, "self.refresh(animated: true)", "self", 0, 0),
    U(views, "weak var delegate: SessionDelegate?", "SessionDelegate", 1, 0),
    U(views, "delegate?.session(self, didSelect: current)", "session", 2, 0),
    U(views, "delegate?.session(self, didSelect: current)", "current", 5, 0),
    U(views, "self.notes.count + offset + limit", "notes", 3, 1),
    U(views, "self.notes.count + offset + limit", "limit", 1, 0),
    U(views, "_ = loader(1)", "loader", 1, 0),
    U(views, "delegate.session(self, didSelect: chosen)", "delegate", 1, 0),
    U(tests, "let journal = Journal()", "Journal", 2, 0),
    U(tests, "journal.last", "last", 1, 1),
  )

  @Test
  fun `the usages table`() {
    assertTrue(table.size >= 30, "at least 30 symbols")
    val notes = indexOfTexts(NOTES, SWIFT_NOTES) { SwiftParser }
    val kit = indexOfTexts(KIT, SWIFT_KIT) { SwiftParser }
    runUsages("swift", listOf(notes, kit), table, mapOf(NOTES to SWIFT_NOTES, KIT to SWIFT_KIT), SwiftParser, SwiftRules)
  }
}
