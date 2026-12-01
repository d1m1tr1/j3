package j3.code.swift

/** The root of the fixture's package, and of the sibling repository whose package it imports a module of. */
internal const val NOTES = "/p/notes"
internal const val KIT = "/p/kit"

private const val Q = "\"\"\""
private const val D = "$"

/** The Swift fixture project: path to text, so no test reads the disk. Four targets of one package; `Storage` lies in a folder of another name. */
internal val SWIFT_NOTES: Map<String, String> = mapOf(
  "Package.swift" to """
    // swift-tools-version:5.9
    import PackageDescription

    let package = Package(
        name: "Notes",
        targets: [
            .target(name: "Core"),
            .target(name: "Storage", dependencies: ["Core"], path: "Sources/Store"),
            .executableTarget(name: "App", dependencies: ["Core", "Storage", "Kit"]),
            .testTarget(name: "CoreTests", dependencies: ["Core"]),
        ]
    )
  """.trimIndent() + "\n",

  "Sources/Core/Note.swift" to """
    import Foundation

    /// One note.
    public struct Note: Identifiable, Equatable {
        public let id: Int
        public var title: String
        public var tags: [Tag] = []
        var draft = false

        public init(id: Int, title: String) {
            self.id = id
            self.title = title
        }

        public init(title: String) {
            self.init(id: Note.nextID(), title: title)
        }

        static func nextID() -> Int {
            counter += 1
            return counter
        }

        public var summary: String {
            let shown = title.isEmpty ? "untitled" : title
            return "\(shown) (\(tags.count) tags, \(Tag.describe(tags.first)))"
        }

        public mutating func add(_ tag: Tag) { tags.append(tag) }

        public mutating func add(tags more: [Tag]) {
            for tag in more { add(tag) }
        }
    }

    var counter = 0

    public struct Tag: Hashable {
        public let name: String

        public init(name: String) { self.name = name }

        static func describe(_ tag: Tag?) -> String {
            guard let tag else { return "none" }
            return tag.name
        }
    }

    public typealias NoteID = Int
  """.trimIndent() + "\n",

  "Sources/Core/Status.swift" to """
    public enum Status: String, CaseIterable {
        case open, done
        case archived = "old"

        public var label: String {
            switch self {
            case .open: return "Open"
            case .done: return "Done"
            case .archived: return "Archived"
            }
        }
    }

    public enum Change {
        case added(Note)
        case renamed(id: NoteID, to: String)
        indirect case batch([Change])

        public var count: Int {
            switch self {
            case .added, .renamed: return 1
            case .batch(let changes): return changes.reduce(0) { ${D}0 + ${D}1.count }
            }
        }
    }
  """.trimIndent() + "\n",

  "Sources/Core/Store.swift" to """
    public protocol Store: AnyObject {
        var notes: [Note] { get }
        func save(_ note: Note) throws
        func find(id: NoteID) -> Note?
    }

    extension Store {
        public func find(title: String) -> Note? {
            notes.first { ${D}0.title == title }
        }

        public var isEmpty: Bool { notes.isEmpty }
    }

    public final class MemoryStore: Store {
        public private(set) var notes: [Note] = []
        private var log = Journal()
        public static let shared = MemoryStore()

        public init() {}

        public func save(_ note: Note) throws {
            guard !note.title.isEmpty else { throw StoreError.emptyTitle }
            notes.append(note)
            log.record(.added(note))
        }

        public func find(id: NoteID) -> Note? {
            for note in notes where note.id == id { return note }
            return nil
        }

        public subscript(index: Int) -> Note { notes[index] }
    }

    public enum StoreError: Error {
        case emptyTitle
        case missing(id: NoteID)
    }

    struct Journal {
        private var entries: [Change] = []
        var last: Change? { entries.last }

        mutating func record(_ change: Change) {
            entries.append(change)
        }
    }

    protocol Sink {
        func emit(_ value: Int)
    }

    extension Sink {
        func emit(_ text: String) {}
    }

    struct Console: Sink {
        func emit(_ value: Int) {}

        func flush() {
            emit("done")
            self.emit(1)
        }
    }

    extension Console {
        func again() { self.flush() }
    }
  """.trimIndent() + "\n",

  "Sources/Core/Platform.swift" to """
    #if os(macOS)
    public func dataFolder() -> String { "~/Library/Notes" }
    #else
    public func dataFolder() -> String { "/var/notes" }
    #endif

    public func slug(_ text: String) -> String { text.lowercased() }

    public func slug(_ text: String, separator: Character) -> String {
        slug(text).replacingOccurrences(of: " ", with: String(separator))
    }

    let help = $Q
        Usage: notes \(slug("X")) add
        func fake() {}
        $Q
    let pattern = #"\(notInterpolated) "quoted""#
    let nested = "a \(slug("b \(dataFolder())")) c"
  """.trimIndent() + "\n",

  "Sources/Core/Note+Format.swift" to """
    extension Note {
        public func formatted(prefix: String = "") -> String {
            prefix + summary + suffix
        }

        var suffix: String { draft ? " (draft)" : "" }

        public struct Style {
            public var bold = false
            public static let plain = Style()
        }
    }

    extension Tag: CustomStringConvertible {
        public var description: String { "#" + name }
    }
  """.trimIndent() + "\n",

  "Sources/Core/Cache.swift" to """
    public struct Cache<Key: Hashable, Value> {
        public struct Entry {
            public let value: Value
            public var hits = 0
        }

        private var entries: [Key: Entry] = [:]
        public static var empty: Self { Self() }

        public init() {}

        public mutating func put(_ value: Value, for key: Key) {
            entries[key] = Entry(value: value)
        }

        public func entry(for key: Key) -> Entry? { entries[key] }

        public func hits(for key: Key) -> Int {
            guard let entry = entry(for: key) else { return 0 }
            return entry.hits
        }
    }

    public actor Counter {
        private var value = 0

        public init() {}

        public func bump(by step: Int = 1) -> Int {
            value += step
            return value
        }
    }

    open class Shape {
        public init() {}

        open func area() -> Double { 0 }

        public func describe() -> String { "shape of \(area())" }
    }

    public final class Square: Shape {
        let side: Double

        public init(side: Double) {
            self.side = side
            super.init()
        }

        override public func area() -> Double { side * side }

        public func double() -> Square { Square(side: side * 2) }
    }
  """.trimIndent() + "\n",

  "Sources/Store/FileStore.swift" to """
    import Core
    import Foundation

    public final class FileStore: Store {
        public var notes: [Note] = []
        let folder: String
        private let fallback: MemoryStore
        lazy var cache: [NoteID: Note] = [:]

        public init(folder: String = dataFolder(), fallback: MemoryStore = .shared) {
            self.folder = folder
            self.fallback = fallback
        }

        public func save(_ note: Note) throws {
            do {
                try write(note)
            } catch let failure as StoreError {
                report(failure)
                try fallback.save(note)
            } catch {
                print(error)
            }
        }

        public func find(id: NoteID) -> Note? {
            if let cached = cache[id] { return cached }
            return fallback.find(id: id)
        }

        private func write(_ note: Note) throws {
            let line = note.formatted(prefix: "- ")
            let url = URL(fileURLWithPath: folder)
            try line.write(to: url, atomically: true, encoding: .utf8)
            notes.append(note)
        }

        private func report(_ failure: StoreError) {
            switch failure {
            case .emptyTitle:
                print("empty")
            case .missing(let id):
                print("missing \(id)")
            }
        }
    }

    extension Note {
        var path: String { "notes/\(id).txt" }
    }
  """.trimIndent() + "\n",

  "Sources/App/main.swift" to """
    import Core
    import Storage
    import Kit

    let store = FileStore()
    var note = Note(title: "First")
    note.add(Tag(name: "home"))
    note.add(tags: [Tag(name: "a"), Tag(name: "b")])
    try store.save(note)

    let found = store.find(id: note.id)
    let byTitle = store.find(title: "First")
    print(found?.summary ?? "none", byTitle?.title ?? "")

    let status: Status = .open
    if status == .done { print(status.label) }

    func describe(_ change: Change) -> String {
        switch change {
        case .added(let added):
            return added.title
        case let .renamed(id, to):
            return "\(id) -> \(to)"
        case .batch(let inner):
            return inner.map { describe(${D}0) }.joined()
        }
    }

    let shout = slug("Hello World", separator: "-")
    let plain = slug("Hello")
    let folder = dataFolder()
    let banner = Banner(text: shout)
    banner.show()
    Kit.log("started")
    let style = Note.Style.plain
    let memory = MemoryStore.shared
    let first = memory[0]
    let unknown = Missing.thing
  """.trimIndent() + "\n",

  // N11: what the compiler's name lookup finds that j3 did not: a generic parameter's constraints, a type alias, a module's name before a type, a key path.
  "Sources/App/Lookup.swift" to """
    import Core
    import Storage

    typealias Shelf = MemoryStore
    typealias Notes = [Note]

    func lookups<S: Store>(in held: S, list: Notes, shelf: Shelf) {
        try? held.save(Note(title: "x"))
        _ = held.isEmpty
        for each in list { _ = each.summary }
        _ = shelf.notes
        let alias = Shelf.shared
        _ = alias.notes
        let kind: Core.Status = .open
        _ = kind
        let path = \Note.title
        _ = path
    }

    func constrained<T>(_ value: T) -> Note? where T: Store {
        value.find(id: 1)
    }

    func unconstrained<U>(_ value: U) {
        _ = value.notes
    }
  """.trimIndent() + "\n",

  "Sources/App/Views.swift" to """
    import Core
    import SwiftUI

    struct NoteRow: View {
        @State private var expanded = false
        let note: Note
        var onOpen: (Note) -> Void = { _ in }

        var body: some View {
            VStack {
                Text(title)
                if expanded { Text(note.summary) }
                Button("Open") { onOpen(note) }
            }
            .padding()
        }

        private var title: String { note.title.uppercased() }

        func toggle() {
            expanded.toggle()
            refresh()
            self.refresh(animated: true)
        }

        func refresh(animated: Bool = false) {
            let label = makeLabel(for: note)
            print(label, animated)
        }
    }

    func makeLabel(for note: Note) -> String { note.title }

    final class Session: ObservableObject {
        @Published var notes: [Note] = []
        private let store: any Store
        weak var delegate: SessionDelegate?
        var current: Note? {
            didSet { delegate?.session(self, didSelect: current) }
        }

        init(store: any Store) { self.store = store }

        func load() async throws {
            let all = store.notes
            notes = all.sorted { ${D}0.id < ${D}1.id }
            current = notes.first
            let loader = { [weak self, limit = all.count] (offset: Int) -> Int in
                guard let self else { return 0 }
                return self.notes.count + offset + limit
            }
            _ = loader(1)
        }

        func rename(to title: String) {
            guard var note = current else { return }
            note.title = title
            current = note
            if let delegate, let chosen = current {
                delegate.session(self, didSelect: chosen)
            }
        }
    }

    protocol SessionDelegate: AnyObject {
        func session(_ session: Session, didSelect note: Note?)
    }
  """.trimIndent() + "\n",

  "Tests/CoreTests/NoteTests.swift" to """
    import XCTest
    @testable import Core

    final class NoteTests: XCTestCase {
        func testDraft() {
            var note = Note(title: "t")
            note.draft = true
            XCTAssertTrue(note.draft)
            XCTAssertEqual(note.formatted(), "t (0 tags, none) (draft)")
            let journal = Journal()
            XCTAssertNil(journal.last)
        }
    }
  """.trimIndent() + "\n",
)

internal val SWIFT_KIT: Map<String, String> = mapOf(
  "Package.swift" to """
    // swift-tools-version:5.9
    import PackageDescription

    let package = Package(name: "Kit", targets: [.target(name: "Kit")])
  """.trimIndent() + "\n",

  "Sources/Kit/Banner.swift" to """
    public struct Banner {
        public let text: String

        public init(text: String) { self.text = text }

        public func show() { log(text) }
    }

    public func log(_ message: String) { print("[kit] " + message) }

    func secret() {}
  """.trimIndent() + "\n",
)
