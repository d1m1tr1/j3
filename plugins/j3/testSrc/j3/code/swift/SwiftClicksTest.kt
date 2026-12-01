package j3.code.swift

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.IndexLimits
import j3.code.IndexView
import j3.code.ListReason
import j3.code.N
import j3.code.O
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.listReason
import j3.code.listTitle
import j3.code.offsetOf
import j3.code.resolve
import j3.code.runClicks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwiftClicksTest {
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
  private val banner = "Sources/Kit/Banner.swift"
  private val lookup = "Sources/App/Lookup.swift"
  private val d = "$"

  private val table = listOf(
    // Sources/Core/Note.swift: members by `self.`, by nothing, by the type's name; locals and what a guard binds
    Click(note, "self.id = id", "id", E(note, "public let id: Int")),
    Click(note, "= id\n        self.title", "id", E(note, "public init(id: Int, title: String) {")),
    Click(note, "self.init(id: Note.nextID(), title: title)", "init", E(note, "public init(id: Int, title: String) {")),
    Click(note, "self.init(id: Note.nextID(), title: title)", "nextID", E(note, "static func nextID()")),
    Click(note, "self.init(id: Note.nextID(), title: title)", "Note", E(note, "public struct Note")),
    Click(note, "counter += 1", "counter", E(note, "var counter = 0")),
    Click(note, "title.isEmpty ? \"untitled\"", "title", E(note, "public var title: String")),
    Click(note, "\\(shown) (\\(tags.count)", "shown", E(note, "let shown")),
    Click(note, "\\(shown) (\\(tags.count)", "tags", E(note, "public var tags")),
    Click(note, "Tag.describe(tags.first)", "describe", E(note, "static func describe")),
    Click(note, "Tag.describe(tags.first)", "Tag", E(note, "public struct Tag")),
    Click(note, "for tag in more { add(tag) }", "add", E(note, "public mutating func add(_ tag: Tag)")),
    Click(note, "for tag in more { add(tag) }", "more", E(note, "public mutating func add(tags more: [Tag])")),
    Click(note, "add(tag) }", "tag", E(note, "for tag in more")),
    Click(note, "return tag.name", "name", E(note, "public let name")),
    Click(note, "return tag.name", "tag", E(note, "guard let tag else")),
    Click(note, "guard let tag else", "tag", E(note, "guard let tag else")),
    Click(note, "tags.append(tag)", "append", N),
    // Sources/Core/Status.swift: cases through what a switch is over, what a pattern binds
    Click(status, "case .open: return", "open", E(status, "case open, done")),
    Click(status, "case .archived:", "archived", E(status, "case archived")),
    Click(status, "case .batch(let changes)", "batch", E(status, "indirect case batch")),
    Click(status, "changes.reduce(0)", "changes", E(status, "case .batch(let changes)")),
    Click(status, "${d}1.count", "count", C(1, status)),
    Click(status, "case renamed(id: NoteID, to: String)", "NoteID", E(note, "public typealias NoteID")),
    // Sources/Core/Store.swift: a protocol, its extension, a class that conforms
    Click(store, "notes.first { ${d}0.title == title }", "notes", E(store, "var notes: [Note] { get }")),
    Click(store, "== title }", "title", E(store, "public func find(title: String)")),
    Click(store, "notes.first { ${d}0.title == title }", "title", C(2, note)),
    Click(store, "throw StoreError.emptyTitle", "emptyTitle", E(store, "case emptyTitle")),
    Click(store, "log.record(.added(note))", "record", E(store, "mutating func record")),
    Click(store, "log.record(.added(note))", "added", C(1, status)),
    Click(store, "log.record(.added(note))", "log", E(store, "private var log")),
    Click(store, "where note.id == id", "note", E(store, "for note in notes where")),
    Click(store, "where note.id == id", "id", E(note, "public let id: Int")),
    Click(store, "public private(set) var notes", "notes", E(store, "public private(set) var notes")),
    Click(store, "notes[index]", "index", E(store, "public subscript(index: Int)")),
    Click(store, "entries.append(change)", "entries", E(store, "private var entries")),
    Click(store, ": Store {\n    public private(set)", "Store", E(store, "public protocol Store")),
    Click(store, "public static let shared = MemoryStore()", "MemoryStore", E(store, "public final class MemoryStore")),
    Click(store, "emit(\"done\")", "emit", C(2, store)),
    Click(store, "self.emit(1)", "emit", C(2, store)),
    Click(store, "{ self.flush() }", "self", E(store, "struct Console: Sink")),
    Click(store, "{ self.flush() }", "flush", E(store, "func flush()")),
    // Sources/Core/Platform.swift: labels tell two functions apart; strings; both branches of #if
    Click(platform, "slug(text).replacingOccurrences", "slug", E(platform, "public func slug(_ text: String) -> String")),
    Click(platform, "Usage: notes \\(slug(\"X\"))", "slug", E(platform, "public func slug(_ text: String) -> String")),
    Click(platform, "func fake() {}", "fake", N),
    Click(platform, "\\(notInterpolated)", "notInterpolated", N),
    Click(platform, "\\(dataFolder())\")) c", "dataFolder", C(2, platform)),
    Click(platform, "with: String(separator))", "separator", E(platform, "public func slug(_ text: String, separator: Character)")),
    Click(platform, "with: String(separator))", "String", O("String")),
    // Sources/Core/Note+Format.swift: an extension's members are the type's, across files
    Click(format, "prefix + summary + suffix", "summary", E(note, "public var summary")),
    Click(format, "prefix + summary + suffix", "suffix", E(format, "var suffix")),
    Click(format, "prefix + summary + suffix", "prefix", E(format, "public func formatted(prefix")),
    Click(format, "draft ? \" (draft)\"", "draft", E(note, "var draft")),
    Click(format, "public static let plain = Style()", "Style", E(format, "public struct Style")),
    Click(format, "\"#\" + name", "name", E(note, "public let name")),
    // Sources/Core/Cache.swift: nested types, generics, Self, an actor, super
    Click(cache, "entries[key] = Entry(value: value)", "Entry", E(cache, "public struct Entry")),
    Click(cache, "entries[key] = Entry(value: value)", "key", E(cache, "public mutating func put")),
    Click(cache, "= entry(for: key) else", "entry", E(cache, "public func entry(for key: Key)")),
    Click(cache, "return entry.hits", "hits", E(cache, "public var hits = 0")),
    Click(cache, "return entry.hits", "entry", E(cache, "guard let entry")),
    Click(cache, "{ Self() }", "Self", E(cache, "public struct Cache")),
    Click(cache, "for key: Key) -> Entry?", "Key", E(cache, "public struct Cache<Key")),
    Click(cache, "value += step", "value", E(cache, "private var value = 0")),
    Click(cache, "value += step", "step", E(cache, "public func bump")),
    Click(cache, "super.init()", "init", E(cache, "public init() {}", line = 36)),
    Click(cache, "shape of \\(area())", "area", E(cache, "open func area()")),
    Click(cache, "Square(side: side * 2)", "Square", E(cache, "public final class Square")),
    Click(cache, "side * 2", "side", E(cache, "let side: Double")),
    Click(cache, "override public func area()", "area", E(cache, "override public func area()")),
    // Sources/Store/FileStore.swift: another module, through `import Core`
    Click(files, ": Store {\n    public var notes", "Store", E(store, "public protocol Store")),
    Click(files, "folder: String = dataFolder()", "dataFolder", C(2, platform)),
    Click(files, "fallback: MemoryStore = .shared", "shared", E(store, "public static let shared")),
    Click(files, "try write(note)", "write", E(files, "private func write")),
    Click(files, "report(failure)", "failure", E(files, "} catch let failure as StoreError {")),
    Click(files, "try fallback.save(note)", "save", E(store, "public func save(_ note: Note) throws {")),
    Click(files, "print(error)", "error", E(files, "} catch {")),
    Click(files, "print(error)", "print", O("print")),
    Click(files, "return fallback.find(id: id)", "find", E(store, "public func find(id: NoteID) -> Note? {")),
    Click(files, "= cache[id] { return cached }", "cache", E(files, "lazy var cache")),
    Click(files, "note.formatted(prefix: \"- \")", "formatted", E(format, "public func formatted")),
    Click(files, "URL(fileURLWithPath: folder)", "URL", O("URL")),
    Click(files, "URL(fileURLWithPath: folder)", "folder", E(files, "let folder: String")),
    Click(files, "line.write(to: url", "write", O("String")),
    Click(files, "encoding: .utf8", "utf8", N),
    Click(files, "case .missing(let id):", "missing", E(store, "case missing(id: NoteID)")),
    Click(files, "missing \\(id)", "id", E(files, "case .missing(let id):")),
    Click(files, "\"notes/\\(id).txt\"", "id", E(note, "public let id")),
    Click(files, "import Core", "Core", E(files, "import Core")),
    // Sources/App/main.swift: the file's own statements, three imported modules, one of another repository
    Click(main, "let store = FileStore()", "FileStore", E(files, "public final class FileStore")),
    Click(main, "note.add(Tag(name: \"home\"))", "add", E(note, "public mutating func add(_ tag: Tag)")),
    Click(main, "note.add(tags: [", "add", E(note, "public mutating func add(tags more")),
    Click(main, "note.add(Tag(name: \"home\"))", "note", E(main, "var note = Note(")),
    Click(main, "note.add(Tag(name: \"home\"))", "Tag", E(note, "public struct Tag")),
    Click(main, "try store.save(note)", "save", E(files, "public func save")),
    Click(main, "store.find(title: \"First\")", "find", E(store, "public func find(title: String)")),
    Click(main, "store.find(id: note.id)", "find", E(files, "public func find(id")),
    Click(main, "note.id)", "id", E(note, "public let id")),
    Click(main, "found?.summary", "summary", E(note, "public var summary")),
    Click(main, "byTitle?.title", "title", E(note, "public var title")),
    Click(main, "let status: Status = .open", "open", E(status, "case open, done")),
    Click(main, "if status == .done", "done", C(1, status)),
    Click(main, "print(status.label)", "label", E(status, "public var label")),
    Click(main, "case .added(let added):", "added", E(status, "case added(Note)")),
    Click(main, "return added.title", "added", E(main, "case .added(let added):")),
    Click(main, "return added.title", "title", C(2, views)),
    Click(main, "\"\\(id) -> \\(to)\"", "to", E(main, "case let .renamed(id, to):")),
    Click(main, "inner.map { describe(${d}0) }", "describe", E(main, "func describe(_ change: Change)")),
    Click(main, "inner.map { describe(${d}0) }", "map", N),
    Click(main, "slug(\"Hello World\", separator: \"-\")", "slug", E(platform, "public func slug(_ text: String, separator")),
    Click(main, "let plain = slug(\"Hello\")", "slug", E(platform, "public func slug(_ text: String) -> String")),
    Click(main, "let folder = dataFolder()", "dataFolder", C(2, platform)),
    Click(main, "Banner(text: shout)", "Banner", E(banner, "public struct Banner", root = KIT)),
    Click(main, "Banner(text: shout)", "shout", E(main, "let shout")),
    Click(main, "banner.show()", "show", E(banner, "public func show()", root = KIT)),
    Click(main, "Kit.log(\"started\")", "log", E(banner, "public func log", root = KIT)),
    Click(main, "Kit.log(\"started\")", "Kit", E(main, "import Kit")),
    Click(main, "Note.Style.plain", "plain", E(format, "public static let plain")),
    Click(main, "Note.Style.plain", "Style", E(format, "public struct Style")),
    Click(main, "MemoryStore.shared", "shared", E(store, "public static let shared")),
    Click(main, "Missing.thing", "thing", N),
    Click(main, "Missing.thing", "Missing", N),
    // Sources/App/Views.swift: types that take after types from outside; closures and what they take in
    Click(views, "Text(title)", "Text", O("Text")),
    Click(views, "Text(title)", "title", E(views, "private var title")),
    Click(views, "if expanded {", "expanded", E(views, "@State private var expanded")),
    Click(views, "Text(note.summary)", "summary", E(note, "public var summary")),
    Click(views, "onOpen(note)", "onOpen", E(views, "var onOpen")),
    Click(views, ".padding()", "padding", N),
    Click(views, "refresh()\n", "refresh", E(views, "func refresh(animated")),
    Click(views, "self.refresh(animated: true)", "refresh", E(views, "func refresh(animated")),
    Click(views, "self.refresh(animated: true)", "self", E(views, "struct NoteRow: View")),
    Click(views, "makeLabel(for: note)", "makeLabel", C(1, views)),
    Click(views, "print(label, animated)", "print", O("print")),
    Click(views, "print(label, animated)", "animated", E(views, "func refresh(animated")),
    Click(views, "@State private var", "State", O("State")),
    Click(views, "weak var delegate: SessionDelegate?", "SessionDelegate", E(views, "protocol SessionDelegate")),
    Click(views, "delegate?.session(self, didSelect: current)", "session", E(views, "func session(_ session: Session")),
    Click(views, "delegate?.session(self, didSelect: current)", "current", E(views, "var current: Note?")),
    Click(views, "let all = store.notes", "notes", E(store, "var notes: [Note] { get }")),
    Click(views, "all.sorted {", "sorted", N),
    Click(views, "${d}0.id < ${d}1.id", "id", C(1, note)),
    Click(views, "limit = all.count]", "count", C(1, status)),
    Click(views, "self.notes.count + offset + limit", "notes", E(views, "@Published var notes")),
    Click(views, "self.notes.count + offset + limit", "limit", E(views, "let loader = { [weak self, limit")),
    Click(views, "self.notes.count + offset + limit", "offset", E(views, "let loader = { [weak self, limit")),
    Click(views, "_ = loader(1)", "loader", E(views, "let loader")),
    Click(views, "note.title = title\n", "title", E(note, "public var title")),
    Click(views, "= title\n        current = note", "title", E(views, "func rename(to title")),
    Click(views, "delegate.session(self, didSelect: chosen)", "session", E(views, "func session(_ session: Session")),
    Click(views, "delegate.session(self, didSelect: chosen)", "delegate", E(views, "if let delegate, let chosen")),
    Click(views, "init(store: any Store) { self.store = store }", "Store", E(store, "public protocol Store")),
    Click(views, "note.title.uppercased()", "uppercased", O("String")),
    Click(views, "@Published var notes", "Published", O("Published")),
    // Tests/CoreTests/NoteTests.swift: @testable sees what is not public
    Click(tests, "note.draft = true", "draft", E(note, "var draft")),
    Click(tests, "XCTAssertTrue(note.draft)", "XCTAssertTrue", O("XCTAssertTrue")),
    Click(tests, "note.formatted()", "formatted", E(format, "public func formatted")),
    Click(tests, "let journal = Journal()", "Journal", E(store, "struct Journal")),
    Click(tests, "journal.last", "last", E(store, "var last")),
    Click(tests, "@testable import Core", "Core", E(tests, "@testable import Core")),
    // N11 (Sources/App/Lookup.swift): a generic parameter's constraints, a type alias, a module's name, a key path, as the compiler looks names up.
    Click(lookup, "held.save(Note", "save", E(store, "func save(_ note: Note) throws")),
    Click(lookup, "_ = held.isEmpty", "isEmpty", E(store, "public var isEmpty")),
    Click(lookup, "_ = each.summary", "summary", E(note, "public var summary")),
    Click(lookup, "_ = shelf.notes", "notes", E(store, "public private(set) var notes")),
    Click(lookup, "let alias = Shelf.shared", "shared", E(store, "public static let shared")),
    Click(lookup, "let alias = Shelf.shared", "Shelf", E(lookup, "typealias Shelf = MemoryStore")),
    Click(lookup, "_ = alias.notes", "notes", E(store, "public private(set) var notes")),
    Click(lookup, "Core.Status = .open", "Status", E(status, "public enum Status")),
    Click(lookup, "Core.Status = .open", "open", E(status, "case open, done")),
    Click(lookup, "\\Note.title", "title", E(note, "public var title")),
    Click(lookup, "value.find(id: 1)", "find", E(store, "func find(id: NoteID) -> Note?")),
  )

  private val notes = indexOfTexts(NOTES, SWIFT_NOTES) { SwiftParser }
  private val kit = indexOfTexts(KIT, SWIFT_KIT) { SwiftParser }

  private fun run(views: List<IndexView>, rows: List<Click>, files: Map<String, String>): Map<String, Int> =
    runClicks("swift", views, rows, files, SwiftParser, SwiftRules)

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 75, "at least 75 rows")
    val counts = run(listOf(notes, kit), table, SWIFT_NOTES)
    assertEquals(0, counts["wrong"])
    assertTrue((SWIFT_NOTES + SWIFT_KIT).filterKeys { it.endsWith(".swift") }.all { !SwiftParser.parse(it.value, it.key).broken }, "every fixture file parses clean")
  }

  @Test
  fun `from the other repository its own names are its own`() {
    val rows = listOf(
      Click(banner, "show() { log(text) }", "log", E(banner, "public func log")),
      Click(banner, "log(text) }", "text", E(banner, "public let text")),
      Click(banner, "print(\"[kit] \" + message)", "message", E(banner, "public func log")),
    )
    run(listOf(kit, notes), rows, SWIFT_KIT)
  }

  @Test
  fun `one name in two branches of a condition is a list of build variants`() {
    val text = SWIFT_NOTES.getValue(main)
    val found = resolve(listOf(notes, kit), main, SwiftParser.parse(text, main), offsetOf(text, "let folder = dataFolder()", "dataFolder"), SwiftRules, IndexLimits())
    found as Resolution.Candidates
    assertEquals(ListReason.VARIANTS, listReason(found))
    assertEquals("In other build variants: dataFolder · 2", listTitle(found))
  }

  @Test
  fun `in a worktree the same clicks land in the worktree, and a changed file is the one seen`() {
    // The worktree changed Note.swift (a line above the struct); every other file is shared with the main checkout.
    val changed = SWIFT_NOTES.getValue(note).replace("/// One note.", "/// One note.\n/// It has tags.")
    val own = indexOfTexts("/w/t1", SWIFT_NOTES.filterKeys { !it.endsWith(".swift") || it == "Package.swift" } + (note to changed)) { SwiftParser }
    val worktree = OverlayIndex("/w/t1", notes, own, notes.paths().filter { it != note }.toSet())
    val texts = SWIFT_NOTES + (note to changed)
    val rows = listOf(
      Click(main, "note.add(Tag(name: \"home\"))", "add", E(note, "public mutating func add(_ tag: Tag)", root = "/w/t1", line = 30)),
      Click(main, "try store.save(note)", "save", E(files, "public func save", root = "/w/t1")),
      Click(main, "let folder = dataFolder()", "dataFolder", C(2, platform)),
      Click(views, "${d}0.id < ${d}1.id", "id", C(1, note)),
    )
    run(listOf(worktree, kit), rows, texts)
    val text = texts.getValue(main)
    val found = resolve(listOf(worktree, kit), main, SwiftParser.parse(text, main), offsetOf(text, "let folder = dataFolder()", "dataFolder"), SwiftRules, IndexLimits()) as Resolution.Candidates
    assertTrue(found.targets.all { it.root == "/w/t1" }, "no candidate is the main checkout's copy")
  }
}
