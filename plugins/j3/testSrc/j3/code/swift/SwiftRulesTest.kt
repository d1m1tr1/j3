package j3.code.swift

import j3.code.IndexLimits
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.usages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwiftRulesTest {
  private fun click(files: Map<String, String>, file: String, at: String, on: String, others: Map<String, Map<String, String>> = emptyMap(), root: String = "/p"): Resolution {
    val views = listOf(indexOfTexts(root, files) { SwiftParser }) + others.map { (root, texts) -> indexOfTexts(root, texts) { SwiftParser } }
    val text = files.getValue(file)
    return resolve(views, file, SwiftParser.parse(text, file), offsetOf(text, at, on), SwiftRules, IndexLimits())
  }

  private fun place(found: Resolution): String? = (found as? Resolution.Exact)?.target?.let { "${it.relative}:${it.decl.line}" }

  @Test
  fun `a loop's element is certain only where the array's declaration is`() {
    val constrained = "struct A { var id: Int }\nstruct B { var id: Int }\nprotocol P {}\nprotocol Q {}\nextension P { var xs: [B] { [] } }\nstruct S<T>: P {}\n" +
      "extension S where T: Q {\n    var xs: [A] { [] }\n}\nfunc run(_ s: S<Int>) {\n    for x in s.xs { _ = x.id }\n}\n"
    assertTrue(click(mapOf("a.swift" to constrained), "a.swift", "_ = x.id", "id") !is Resolution.Exact, "an array of a constrained extension is not known to be the one")
    val chained = "struct Note { var id: Int }\nstruct Other { var id: Int }\ntypealias Notes = [Note]\ntypealias MoreNotes = Notes\nfunc run(_ xs: MoreNotes) {\n    for x in xs { _ = x.id }\n}\n"
    assertEquals("a.swift:1", place(click(mapOf("a.swift" to chained), "a.swift", "_ = x.id", "id")), "an alias of an alias of an array")
  }

  @Test
  fun `a loop's element through a constrained member or alias on the way is not certain`() {
    val viaMember = "struct A { var id: Int }\nstruct B { var id: Int }\nstruct AStore { var xs: [A] }\nstruct BStore { var xs: [B] }\nprotocol P {}\nprotocol Q {}\n" +
      "extension P { var store: BStore { BStore(xs: []) } }\nstruct S<T>: P {}\nextension S where T: Q { var store: AStore { AStore(xs: []) } }\n" +
      "func run(_ s: S<Int>) {\n    for x in s.store.xs { _ = x.id }\n}\n"
    assertTrue(click(mapOf("a.swift" to viaMember), "a.swift", "_ = x.id", "id") !is Resolution.Exact)
    val viaAlias = "struct A { var id: Int }\nstruct B { var id: Int }\ntypealias As = [A]\ntypealias Bs = [B]\nprotocol P {}\nprotocol Q {}\n" +
      "extension P { typealias Items = Bs }\nstruct S<T>: P {}\nextension S where T: Q { typealias Items = As }\nfunc run(_ xs: S<Int>.Items) {\n    for x in xs { _ = x.id }\n}\n"
    assertTrue(click(mapOf("a.swift" to viaAlias), "a.swift", "_ = x.id", "id") !is Resolution.Exact)
    val composed = "protocol A { func hit(_ value: String) }\nprotocol B {}\nprotocol C { func hit(_ value: Int) }\nfunc run<T: A & B>(_ value: T) where T: C {\n    value.hit(\"text\")\n}\n"
    assertTrue(click(mapOf("a.swift" to composed), "a.swift", "value.hit(", "hit") !is Resolution.Exact, "a bound written inline that is no one type is still a bound")
  }

  @Test
  fun `two bounds of one parameter are not one`() {
    val text = "protocol A { func hit(_ value: Int) }\nprotocol B { func hit(_ value: String) }\nfunc run<T>(_ value: T) where T: A, T: B {\n    value.hit(\"text\")\n}\n" +
      "func walk<U: A>(_ value: U) where U: B {\n    value.hit(1)\n}\n"
    assertTrue(click(mapOf("a.swift" to text), "a.swift", "value.hit(\"text\")", "hit") !is Resolution.Exact)
    assertTrue(click(mapOf("a.swift" to text), "a.swift", "value.hit(1)", "hit") !is Resolution.Exact)
  }

  @Test
  fun `brackets deep in a type and where clauses of many methods take time in proportion`() {
    val deep = "let xs: " + "[\n".repeat(100_000) + "Int" + "\n]".repeat(100_000) + "\n"
    SwiftParser.parse(deep, "a.swift")
    fun methods(count: Int) = "protocol P {}\nstruct Box<T> {\n" + (0 until count).joinToString("") { "    func f$it<U>(_ value: U) where T: P {}\n" } + "}\n"
    fun measure(count: Int): Long {
      val text = methods(count)
      SwiftParser.parse(text, "a.swift")
      val started = System.nanoTime()
      SwiftParser.parse(text, "a.swift")
      return (System.nanoTime() - started) / 1_000_000
    }
    val small = measure(2_500)
    val large = measure(10_000)
    assertTrue(large <= maxOf(500, small * 12), "four times the methods took $large ms against $small ms")
  }

  @Test
  fun `the targets of a manifest`() {
    val manifest = "// swift-tools-version:5.9\nimport PackageDescription\nlet package = Package(name: \"P\", products: [.library(name: \"L\", targets: [\"Core\"])], targets: [\n" +
                   "  .target(name: \"Core\", dependencies: [.product(name: \"X\", package: \"x\")]),\n  .target(name: \"UI\", dependencies: [\"Core\"], path: \"App/UI/\"),\n" +
                   "  .executableTarget(\n    name: \"cli\",\n    path: \"./Tools/cli\"),\n  .testTarget(name: \"CoreTests\"), .target(name: \"Out\", path: \"../elsewhere\"), .target(name: \"Abs\", path: \"/etc\"),\n" +
                   "  .target(name: \"Root\", path: \".\"), .binaryTarget(name: \"Bin\", path: \"b.xcframework\"), .target(name: \"Made\\(up)\"),\n  // .target(name: \"Commented\")\n])\n"
    assertEquals(mapOf("Core" to "Sources/Core", "UI" to "App/UI", "cli" to "Tools/cli", "CoreTests" to "Tests/CoreTests", "Root" to ""), swiftModules(manifest))
    assertEquals(emptyMap<String, String>(), swiftModules("not a manifest ((("))
    assertEquals(emptyMap<String, String>(), swiftModules(""))
  }

  @Test
  fun `folders without a manifest are one module, and an import of nothing in the root is outside`() {
    val files = mapOf(
      "App/Model.swift" to "import Foundation\n\nstruct Model {\n    var name = \"\"\n    func greet() -> String { hello(name) }\n}\n",
      "App/Sub/Helpers.swift" to "func hello(_ who: String) -> String { \"hi \" + who }\n",
      "AppTests/ModelTests.swift" to "@testable import App\n\nfunc check() {\n    let m = Model()\n    _ = m.greet()\n    _ = Foundation.Date()\n    _ = App.Model()\n}\n",
    )
    assertEquals("App/Sub/Helpers.swift:1", place(click(files, "App/Model.swift", "hello(name)", "hello")))
    assertEquals("App/Model.swift:5", place(click(files, "AppTests/ModelTests.swift", "m.greet()", "greet")))
    assertEquals("App/Model.swift:3", place(click(files, "AppTests/ModelTests.swift", "let m = Model()", "Model")))
    assertEquals(Resolution.Outside("Foundation"), click(files + ("x.swift" to "import Foundation\nlet d = Foundation.Date()\n"), "x.swift", "Foundation.Date()", "Date"))
    assertEquals(Resolution.Outside("Date"), click(files + ("x.swift" to "import Foundation\nlet d = Date()\n"), "x.swift", "= Date()", "Date"))
    assertEquals(Resolution.Nothing, click(files + ("x.swift" to "let d = Date()\n"), "x.swift", "= Date()", "Date"), "with nothing imported from outside it is not said to be there")
  }

  private val two = mapOf(
    "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\"), .target(name: \"App\"), .testTarget(name: \"CoreTests\")])\n",
    "Sources/Core/Thing.swift" to "public struct Thing {\n    public var open = 1\n    var hidden = 2\n    public init() {}\n}\n\nstruct Secret {}\npublic func make() -> Thing { Thing() }\nfunc inner() {}\n",
    "Sources/App/main.swift" to "import Core\n\nlet t = make()\n_ = t.open\n_ = t.hidden\ninner()\n_ = Secret()\n_ = Core.Thing()\n_ = Core.Secret()\n",
    "Tests/CoreTests/T.swift" to "@testable import Core\n\nfunc test() {\n    let t = make()\n    _ = t.hidden\n    inner()\n    _ = Secret()\n}\n",
    "Sources/Other/o.swift" to "let x = make()\nstruct Local { func run() { inner() } }\n",
  )

  @Test
  fun `another module is seen through its import, and only what it makes public`() {
    assertEquals("Sources/Core/Thing.swift:8", place(click(two, "Sources/App/main.swift", "let t = make()", "make")))
    assertEquals("Sources/Core/Thing.swift:2", place(click(two, "Sources/App/main.swift", "t.open", "open")))
    assertTrue(click(two, "Sources/App/main.swift", "t.hidden", "hidden") !is Resolution.Exact, "a member that is not public is not what another module means")
    assertTrue(click(two, "Sources/App/main.swift", "inner()", "inner") !is Resolution.Exact)
    assertTrue(click(two, "Sources/App/main.swift", "_ = Secret()", "Secret") !is Resolution.Exact)
    assertEquals("Sources/Core/Thing.swift:1", place(click(two, "Sources/App/main.swift", "Core.Thing()", "Thing")))
    assertTrue(click(two, "Sources/App/main.swift", "Core.Secret()", "Secret") !is Resolution.Exact)
    assertEquals("Sources/Core/Thing.swift:3", place(click(two, "Tests/CoreTests/T.swift", "t.hidden", "hidden")), "@testable sees it")
    assertEquals("Sources/Core/Thing.swift:9", place(click(two, "Tests/CoreTests/T.swift", "inner()", "inner")))
    assertEquals("Sources/Core/Thing.swift:7", place(click(two, "Tests/CoreTests/T.swift", "_ = Secret()", "Secret")))
    // A file of no target that imports nothing: the name is found by name alone, and listed.
    val unimported = click(two, "Sources/Other/o.swift", "let x = make()", "make")
    assertTrue(unimported is Resolution.Candidates && unimported.byName, unimported.toString())
    assertTrue(click(two, "Sources/Other/o.swift", "{ inner() }", "inner").let { it is Resolution.Candidates && it.byName })
  }

  @Test
  fun `labels tell functions of one name apart, across files and up the types`() {
    val files = mapOf(
      "a.swift" to "func load(id: Int) {}\nfunc load(name: String, strict: Bool = false) {}\nfunc load(_ a: Int) {}\nfunc load(_ a: String) {}\n",
      "b.swift" to "func load(path: String, then: () -> Void) {}\n\nfunc use() {\n    load(id: 1)\n    load(name: \"n\")\n    load(name: \"n\", strict: true)\n    load(path: \"p\") { }\n    load(3)\n    load(other: 1)\n    let f = load\n}\n" +
                   "class Base { func add(item: Int) {}\n  func add(_ x: Int) {} }\nclass Child: Base {\n  override func add(_ x: Int) {}\n  func go() {\n    add(item: 1)\n    add(2)\n    self.add(item: 3)\n    add(none: 4)\n  }\n}\n",
    )
    assertEquals("a.swift:1", place(click(files, "b.swift", "load(id: 1)", "load")))
    assertEquals("a.swift:2", place(click(files, "b.swift", "load(name: \"n\")", "load")), "a parameter with a default may be left out")
    assertEquals("a.swift:2", place(click(files, "b.swift", "load(name: \"n\", strict: true)", "load")))
    assertEquals("b.swift:1", place(click(files, "b.swift", "load(path: \"p\") { }", "load")), "a closure after the call stands for the last parameter")
    assertEquals(2, (click(files, "b.swift", "load(3)", "load") as Resolution.Candidates).total, "what only the types of the arguments tell apart is a list")
    assertEquals(5, (click(files, "b.swift", "load(other: 1)", "load") as Resolution.Candidates).total, "labels that fit none leave all of them")
    assertEquals(5, (click(files, "b.swift", "let f = load", "load") as Resolution.Candidates).total)
    assertEquals("b.swift:12", place(click(files, "b.swift", "add(item: 1)", "add")), "the parent's, which the labels fit, not the child's of that name")
    assertEquals("b.swift:15", place(click(files, "b.swift", "add(2)", "add")), "the child's own before the parent's of the same labels")
    assertEquals("b.swift:12", place(click(files, "b.swift", "self.add(item: 3)", "add")))
    assertTrue(click(files, "b.swift", "add(none: 4)", "add") is Resolution.Candidates)
  }

  @Test
  fun `a type from outside may hold a name, a known protocol of Swift's own only its own`() {
    val files = mapOf(
      "a.swift" to "import UIKit\n\nfunc layout() {}\nfunc helper() {}\nstruct Model {}\n",
      "b.swift" to "import UIKit\n\nclass Screen: UIViewController {\n    func show() {\n        layout()\n        let m = Model()\n        view.addSubview(m)\n        dismiss(animated: true)\n        self.title = \"x\"\n    }\n}\n" +
                   "struct Plain: Equatable, Codable {\n    func run() {\n        helper()\n        encode(1)\n    }\n}\nextension String {\n    func shout() -> String { helper(); return uppercased() }\n}\nfunc top() { let s: String = \"\"; _ = s.shout(); _ = s.count }\n",
    )
    val layout = click(files, "b.swift", "layout()", "layout")
    assertTrue(layout is Resolution.Candidates && !layout.byName && layout.total == 1, "a function of the module under a class from outside is offered, not opened: $layout")
    assertEquals("a.swift:5", place(click(files, "b.swift", "let m = Model()", "Model")), "a type's name is the module's")
    assertEquals(Resolution.Outside("UIViewController"), click(files, "b.swift", "view.addSubview(m)", "view"))
    assertEquals(Resolution.Outside("UIViewController"), click(files, "b.swift", "dismiss(animated: true)", "dismiss"))
    assertEquals(Resolution.Outside("UIViewController"), click(files, "b.swift", "self.title = \"x\"", "title"))
    assertEquals("a.swift:4", place(click(files, "b.swift", "helper()\n        encode", "helper")), "Equatable and Codable hold no helper")
    assertEquals(Resolution.Outside("Codable"), click(files, "b.swift", "encode(1)", "encode"))
    assertTrue(click(files, "b.swift", "{ helper(); return", "helper") is Resolution.Candidates, "String itself may hold any name")
    assertTrue(click(files, "b.swift", "s.shout()", "shout").let { it is Resolution.Candidates && !it.byName && it.total == 1 }, "a function the roots add to a type from outside is offered: the type may have one of that name")
    assertEquals(Resolution.Outside("String"), click(files, "b.swift", "s.count", "count"))
  }

  @Test
  fun `a member shadows a name of the file, and a local name shadows a member`() {
    val files = mapOf(
      "a.swift" to "let count = 0\nfunc reset() {}\n\nstruct Box {\n    var count = 1\n    func reset() {}\n    func run(count other: Int) -> Int {\n        reset()\n        let size = count\n        let count = 5\n        return count + other + size\n    }\n    static func make() -> Int { count }\n}\n\nfunc free() -> Int { reset(); return count }\n",
    )
    assertEquals("a.swift:6", place(click(files, "a.swift", "reset()\n        let size", "reset")))
    assertEquals("a.swift:5", place(click(files, "a.swift", "let size = count", "count")), "before the local of that name is declared it is the member")
    assertEquals("a.swift:10", place(click(files, "a.swift", "return count + other", "count")))
    assertEquals("a.swift:7", place(click(files, "a.swift", "return count + other", "other")))
    assertEquals("a.swift:2", place(click(files, "a.swift", "{ reset(); return count }", "reset")))
    assertEquals("a.swift:1", place(click(files, "a.swift", "; return count }", "count")))
  }

  @Test
  fun `two types of one name in two modules keep their members apart`() {
    val files = mapOf(
      "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"A\"), .target(name: \"B\"), .target(name: \"App\")])\n",
      "Sources/A/Item.swift" to "public struct Item {\n    public init() {}\n    public var a = 1\n}\n",
      "Sources/B/Item.swift" to "public struct Item {\n    public init() {}\n    public var b = 1\n    public var title = \"\"\n}\npublic func makeB() -> Item { Item() }\n",
      "Sources/App/main.swift" to "import A\nimport B\n\nlet one = A.Item()\n_ = one.a\n_ = one.title\nlet other = makeB()\n_ = other.title\nlet either = Item()\n_ = either.title\n",
    )
    assertEquals("Sources/A/Item.swift:3", place(click(files, "Sources/App/main.swift", "one.a", "a")))
    assertTrue(click(files, "Sources/App/main.swift", "one.title", "title") !is Resolution.Exact, "A's Item has no title: B's is not it")
    assertEquals("Sources/B/Item.swift:4", place(click(files, "Sources/App/main.swift", "other.title", "title")))
    assertTrue(click(files, "Sources/App/main.swift", "let either = Item()", "Item") is Resolution.Candidates)
    assertTrue(click(files, "Sources/App/main.swift", "either.title", "title") !is Resolution.Exact, "which Item it is, is not known")
  }

  @Test
  fun `a type that takes after itself, or two after each other, end`() {
    val files = mapOf("a.swift" to "class A: B { func a() {} }\nclass B: A { func b() {} }\nclass C: C {}\ntypealias T = T\nfunc f(x: A, y: C, z: T) {\n    x.b()\n    x.nope()\n    y.nope()\n    z.nope()\n}\n")
    assertEquals("a.swift:2", place(click(files, "a.swift", "x.b()", "b")))
    for (at in listOf("x.nope()", "y.nope()", "z.nope()")) assertTrue(click(files, "a.swift", at, "nope") !is Resolution.Exact)
  }

  @Test
  fun `self is no usage of its type, and an extension's self searches nothing`() {
    val files = mapOf("a.swift" to "struct S {\n    var v = 1\n    func f() -> Int { self.v + self.v }\n}\nextension S {\n    func g() -> Int { self.v }\n}\nlet s = S()\n")
    val view = indexOfTexts("/p", files) { SwiftParser }
    val text = files.getValue("a.swift")
    val onSelf = resolve(listOf(view), "a.swift", SwiftParser.parse(text, "a.swift"), offsetOf(text, "self.v + self.v", "self"), SwiftRules, IndexLimits()) as Resolution.Exact
    val result = usages(listOf(view), onSelf.target)
    assertEquals(Triple("S", 2, 0), Triple(result.name, result.certain, result.byName), "the type's usages, its name where an extension and a value name it")
    val inExtension = resolve(listOf(view), "a.swift", SwiftParser.parse(text, "a.swift"), offsetOf(text, "{ self.v }", "self"), SwiftRules, IndexLimits()) as Resolution.Exact
    assertEquals("S" to 1, inExtension.target.decl.name to inExtension.target.decl.line, "in an extension self is the type that is extended")
    val fromExtension = usages(listOf(view), inExtension.target)
    assertEquals(Triple("S", 2, 0), Triple(fromExtension.name, fromExtension.certain, fromExtension.byName))
  }

  @Test
  fun `self in an extension is the extended type where the roots declare it, else it is outside`() {
    val files = mapOf(
      "a.swift" to "struct S {\n    var v = 1\n    struct In { var w = 2 }\n}\n",
      "b.swift" to "extension S {\n    func g() -> Int { self.v }\n    struct Deep { func d() { _ = self } }\n}\nextension S.In {\n    func h() -> Int { self.w }\n}\n" +
                   "extension String {\n    func me() -> String { self }\n}\nextension Missing {\n    func m() { _ = self }\n}\nfunc free() { _ = self }\n",
    )
    assertEquals("a.swift:1", place(click(files, "b.swift", "{ self.v }", "self")), "the type's declaration in another file")
    assertEquals("a.swift:2", place(click(files, "b.swift", "{ self.v }", "v")))
    assertEquals("b.swift:3", place(click(files, "b.swift", "{ _ = self } }", "self")), "a type declared in an extension is its own self")
    assertEquals("a.swift:3", place(click(files, "b.swift", "{ self.w }", "self")))
    assertEquals(Resolution.Outside("String"), click(files, "b.swift", "-> String { self }", "self"))
    assertEquals(Resolution.Outside("Missing"), click(files, "b.swift", "func m() { _ = self }", "self"))
    assertEquals(Resolution.Nothing, click(files, "b.swift", "func free() { _ = self }", "self"))
    val twice = mapOf("a.swift" to "#if A\nstruct S {}\n#else\nstruct S {}\n#endif\nextension S { func g() { _ = self } }\n")
    assertEquals(2, (click(twice, "a.swift", "{ _ = self }", "self") as Resolution.Candidates).total, "declared twice it is a list")
  }

  @Test
  fun `beside a function of the same labels in an extension of a protocol the type's own is listed, not opened`() {
    val direct = mapOf("a.swift" to "protocol P { func f(_ x: Int) }\nextension P { func f(_ x: String) {} }\nstruct S: P { func f(_ x: Int) {}\n  func run() { f(\"inside\") } }\nfunc demo(_ s: S) { s.f(\"text\"); let g = s.f }\n")
    fun lines(found: Resolution): List<Int> = (found as Resolution.Candidates).targets.map { it.decl.line }.sorted()
    assertEquals(listOf(2, 3), lines(click(direct, "a.swift", "s.f(\"text\")", "f")), "the extension's may be the one called: the types of the arguments are not read")
    assertEquals(listOf(2, 3), lines(click(direct, "a.swift", "f(\"inside\")", "f")))
    assertEquals(listOf(2, 3), lines(click(direct, "a.swift", "let g = s.f", "f")), "named without its arguments")
    val inherited = mapOf(
      "a.swift" to "protocol P { func f(_ x: Int) }\nprotocol Q: P {}\nclass Base: Q { func f(_ x: Int) {}\n  func other(a: Int) {} }\nclass Child: Base { override func f(_ x: Int) {} }\nfunc demo(_ s: Base, _ c: Child) { s.f(\"text\"); c.f(\"text\"); s.other(a: 1) }\n",
      "b.swift" to "extension P {\n    func f(_ x: String) {}\n    func other(b: Int) {}\n}\n",
    )
    val through = click(inherited, "a.swift", "s.f(\"text\")", "f") as Resolution.Candidates
    assertEquals(setOf("a.swift:3", "b.swift:2"), through.targets.map { "${it.relative}:${it.decl.line}" }.toSet(), "through a protocol that takes after it, in another file")
    assertEquals(setOf("a.swift:5", "b.swift:2"), (click(inherited, "a.swift", "c.f(\"text\")", "f") as Resolution.Candidates).targets.map { "${it.relative}:${it.decl.line}" }.toSet())
    assertEquals("a.swift:4", place(click(inherited, "a.swift", "s.other(a: 1)", "other")), "other labels are another function")
  }

  @Test
  fun `an import of the root's own folder in a root without a manifest is not said to be outside`() {
    val files = mapOf(
      "App/Model.swift" to "struct Model {\n    var name = \"\"\n}\n",
      "AppTests/ModelTests.swift" to "@testable import App\n\nfunc check() {\n    let m = Model()\n    _ = App.Model()\n    _ = Unknown()\n    _ = App.Nope()\n}\n",
    )
    val tests = "AppTests/ModelTests.swift"
    assertEquals("App/Model.swift:1", place(click(files, tests, "let m = Model()", "Model")))
    val through = click(files, tests, "App.Model()", "Model")
    assertTrue(through is Resolution.Candidates && !through.byName && through.total == 1 && through.targets[0].relative == "App/Model.swift", "the module is told by its folder's name alone: offered, not opened: $through")
    assertEquals(Resolution.Nothing, click(files, tests, "_ = Unknown()", "Unknown"), "nothing is imported from outside")
    assertEquals(Resolution.Nothing, click(files, tests, "App.Nope()", "Nope"))
    assertEquals("$tests:1", place(click(files, tests, "= App.Model()", "App")), "the module's name is the import's, as any module's is")
    // The root's own name is its module's too.
    val named = mapOf("Model.swift" to "struct Model {}\n", "Tests/T.swift" to "import MyApp\nimport Other\n\nfunc check() {\n    _ = MyApp.Model()\n    _ = Other.Model()\n}\n")
    assertTrue(click(named, "Tests/T.swift", "MyApp.Model()", "Model", root = "/w/MyApp").let { it is Resolution.Candidates && it.total == 1 })
    assertEquals(Resolution.Outside("Other"), click(named, "Tests/T.swift", "Other.Model()", "Model", root = "/w/MyApp"))
    // With a manifest the modules are the manifest's: a folder's name is none.
    val manifest = files + ("Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\")])\n")
    assertEquals(Resolution.Outside("App"), click(manifest, tests, "App.Model()", "Model"))
  }
  @Test
  fun `what a guard binds is not seen in its else, an extension sees its type's parameters, an optional is Optional until it is unwrapped`() {
    val files = mapOf(
      "a.swift" to "struct Key {}\nstruct Element {}\nstruct Box<Key, Value> {\n    var value: Value?\n    var first: Key?\n}\nextension Box {\n    func key() -> Key? { first }\n}\n" +
                   "extension Array {\n    func head() -> Element? { nil }\n}\n",
      "b.swift" to "struct Item { var name = \"\"\n  func map() {}\n  var next: Item? }\nclass Holder {\n    var item: Item?\n    func run(other: Item?) {\n" +
                   "        guard let item = item, item.name == \"\" else { use(item); return }\n        use(item.name)\n        other.map()\n        other?.map()\n        other!.map()\n" +
                   "        if let other { other.map() }\n        let n = other?.next\n        n.map()\n        let c = other as? Item\n        c.map()\n    }\n}\nfunc use(_ x: Any) {}\n",
    )
    assertEquals("a.swift:3", place(click(files, "a.swift", "func key() -> Key?", "Key")), "the type's own parameter, not the module's type of that name")
    assertTrue(click(files, "a.swift", "func head() -> Element?", "Element") is Resolution.Candidates, "a type from outside has its own Element")
    assertEquals("b.swift:5", place(click(files, "b.swift", "else { use(item); return }", "item")), "in the else of a guard the name is what it was before")
    assertEquals("b.swift:7", place(click(files, "b.swift", "item.name == \"\" else", "item")), "in the conditions after its own it is what was bound")
    assertEquals("b.swift:7", place(click(files, "b.swift", "use(item.name)", "item")))
    assertEquals("b.swift:1", place(click(files, "b.swift", "use(item.name)", "name")))
    assertEquals(Resolution.Outside("Optional"), click(files, "b.swift", "other.map()\n        other?", "map"))
    assertEquals("b.swift:2", place(click(files, "b.swift", "other?.map()", "map")))
    assertEquals("b.swift:2", place(click(files, "b.swift", "other!.map()", "map")))
    assertEquals("b.swift:2", place(click(files, "b.swift", "{ other.map() }", "map")))
    assertEquals(Resolution.Outside("Optional"), click(files, "b.swift", "n.map()", "map"), "what a chain through `?` gives is optional")
    assertEquals(Resolution.Outside("Optional"), click(files, "b.swift", "c.map()", "map"))
  }
  @Test
  fun `what the default of a switch declares is seen there, and nowhere else`() {
    val files = mapOf("a.swift" to "struct S {\n    var size = 0\n    func f(k: Int) -> Int {\n        switch k {\n        case 1:\n            let size = 1\n            return size\n        default:\n            let other = 2\n            return other + size\n        }\n    }\n}\n")
    assertEquals("a.swift:6", place(click(files, "a.swift", "return size", "size")))
    assertEquals("a.swift:9", place(click(files, "a.swift", "return other + size", "other")))
    assertEquals("a.swift:2", place(click(files, "a.swift", "return other + size", "size")), "the first case's local is not seen in the default")
  }
  @Test
  fun `where only the types of the arguments could tell, nothing is opened`() {
    val generic = mapOf("a.swift" to "struct Pair<A, B> {}\nfunc f(_ p: Pair<Int, String>) {}\nfunc f(_ x: Int, _ y: Int) {}\nfunc demo() { f(Pair<Int, String>()) }\n")
    assertEquals("a.swift:2", place(click(generic, "a.swift", "f(Pair<Int, String>())", "f")), "the commas of a generic type part no arguments")
    val up = mapOf("a.swift" to "class Base { func f(_ s: String) {}\n  func g() {}\n  var v = 1 }\nclass Child: Base { func f(_ n: Int) {}\n  override func g() {} }\nprotocol P { func h() }\nextension P { func h() {} }\nstruct S: P { func h() {} }\n" +
                                "func demo(_ c: Child, _ s: S) { c.f(\"hello\"); c.g(); s.h() }\n")
    assertEquals(2, (click(up, "a.swift", "c.f(\"hello\")", "f") as Resolution.Candidates).total, "the parent's of the same labels may be the one")
    assertEquals("a.swift:5", place(click(up, "a.swift", "c.g()", "g")), "what overrides is the one")
    assertEquals(2, (click(up, "a.swift", "s.h()", "h") as Resolution.Candidates).total, "the type's own and the one in the protocol's extension: which is called the types of the arguments tell, and they are not read")
    val outside = mapOf("a.swift" to "extension String { func hasPrefix(_ n: Int) -> Bool { false }\n  var shout: String { self } }\nfunc demo(_ s: String) { _ = s.hasPrefix(\"a\"); _ = s.shout }\n")
    assertTrue(click(outside, "a.swift", "s.hasPrefix(\"a\")", "hasPrefix") is Resolution.Candidates, "the type's own function of that name is not seen")
    assertEquals("a.swift:2", place(click(outside, "a.swift", "s.shout", "shout")))
    val constrained = mapOf("a.swift" to "protocol P { func f() }\nextension P { func f() {} }\nstruct S<T>: P {}\nextension S where T == Int { func f() {}\n  func only() {} }\nfunc demo(_ s: S<String>) { s.f(); s.only() }\n")
    assertTrue(click(constrained, "a.swift", "s.f()", "f").let { it is Resolution.Candidates && it.total == 3 }, "an extension under a condition may not apply")
    assertTrue(click(constrained, "a.swift", "s.only()", "only") is Resolution.Candidates)
    val compared = mapOf("a.swift" to "enum A { case pick }\nfunc demo(_ a: A) { _ = a == .pick; let b: A = .pick; switch a { case .pick: break } }\n")
    assertTrue(click(compared, "a.swift", "a == .pick", "pick") is Resolution.Candidates, "what an operator compares with may be of another type")
    assertEquals("a.swift:1", place(click(compared, "a.swift", "let b: A = .pick", "pick")))
    assertEquals("a.swift:1", place(click(compared, "a.swift", "case .pick:", "pick")))
    val listed = mapOf("a.swift" to "let x = 0\nlet err = 0\nenum E: Error { case bad }\nfunc demo() {\n    let x = 1, y = x\n    print(y)\n    do { throw E.bad } catch let err where err is E {} catch {}\n}\n")
    assertEquals("a.swift:5", place(click(listed, "a.swift", "y = x", "x")), "the name before it in the same statement")
    assertEquals("a.swift:7", place(click(listed, "a.swift", "where err is E", "err")), "what a catch binds is seen in its condition")
    val tried = mapOf("a.swift" to "struct S { func map(_ n: Int) {} }\nfunc make() throws -> S { S() }\nfunc demo() {\n    let v = try? make()\n    v.map(1)\n    if let w = try? make() { w.map(2) }\n}\n")
    assertEquals(Resolution.Outside("Optional"), click(tried, "a.swift", "v.map(1)", "map"))
    assertEquals("a.swift:1", place(click(tried, "a.swift", "w.map(2)", "map")))
    val modules = mapOf(
      "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\"), .target(name: \"App\")])\n",
      "Sources/Core/c.swift" to "public func show(_ s: String) {}\n",
      "Sources/App/a.swift" to "import Core\n\nfunc show(_ n: Int) {}\nfunc demo() { show(\"x\") }\n",
    )
    assertEquals(2, (click(modules, "Sources/App/a.swift", "show(\"x\")", "show") as Resolution.Candidates).total, "an imported function of the same labels may be the one")
  }
  @Test
  fun `comparisons in arguments, overloads beside an override, a protocol's extension, references, and what stands under a condition's line`() {
    val compared = mapOf("a.swift" to "func f(_ x: Bool) {}\nfunc f(_ x: Bool, _ y: Bool) {}\nfunc demo(a: Int, b: Int, c: Int, d: Int) { f(a<b,c>d) }\n")
    assertEquals(2, (click(compared, "a.swift", "f(a<b,c>d)", "f") as Resolution.Candidates).total, "two comparisons or one generic type: not told, so not opened")
    val asked = mapOf("a.swift" to "struct Pair<A, B> {}\nlet FLAG = true\nfunc f(_ x: Bool) {}\nfunc f(_ x: Bool, _ y: Bool) {}\nfunc demo(_ x: Any) { f(x is Pair<Int, Int> ? true : false) }\n#if /* why */ FLAG\nlet value = 1\n#endif\nlet after = value\n")
    assertTrue(click(asked, "a.swift", "f(x is Pair", "f") is Resolution.Candidates)
    assertEquals(Resolution.Nothing, click(asked, "a.swift", "*/ FLAG", "FLAG"), "what stands on a condition's line after a comment is still the condition")
    assertEquals("a.swift:7", place(click(asked, "a.swift", "let after = value", "value")))
    val over = mapOf("a.swift" to "class Base { func f(_ x: Int) {}\n  func f(_ x: String) {}\n  func g() {} }\nclass Mid: Base { override func g() {} }\nclass Child: Mid { override func f(_ x: Int) {}\n  override func g() {} }\n" +
                                  "func demo(_ c: Child) { c.f(\"s\"); c.g() }\n")
    assertEquals(3, (click(over, "a.swift", "c.f(\"s\")", "f") as Resolution.Candidates).total, "which of the parent's two it overrides is not known")
    assertEquals("a.swift:6", place(click(over, "a.swift", "c.g()", "g")), "one further up, overridden all the way down")
    val proto = mapOf("a.swift" to "protocol P { func h() }\nextension P { func f(_ x: String) {}\n  func h() {} }\nstruct S: P { func f(_ x: Int) {}\n  func h() {} }\nfunc demo(_ s: S) { s.f(\"s\"); s.h() }\n")
    assertEquals(2, (click(proto, "a.swift", "s.f(\"s\")", "f") as Resolution.Candidates).total, "what only an extension of the protocol has is not what the type's stands for")
    assertEquals(2, (click(proto, "a.swift", "s.h()", "h") as Resolution.Candidates).total)
    val modules = mapOf(
      "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\"), .target(name: \"App\"), .target(name: \"A\", path: \"Shared\", sources: [\"A\"]), .target(name: \"B\", path: \"Shared\", sources: [\"B\"]), .plugin(name: \"Tool\")])\n",
      "Sources/Core/c.swift" to "public func show(_ s: String) {}\npublic func helper() {}\n",
      "Sources/App/a.swift" to "import Core\n\nfunc show(_ n: Int) {}\nlet callback: (String) -> Void = show\n",
      "Shared/A/a.swift" to "func helper() {}\n",
      "Shared/B/b.swift" to "import Core\n\nfunc run() { helper() }\n",
    )
    assertEquals(2, (click(modules, "Sources/App/a.swift", "= show", "show") as Resolution.Candidates).total, "a function named without its arguments may be the imported one")
    assertTrue(click(modules, "Shared/B/b.swift", "{ helper() }", "helper") !is Resolution.Exact, "two targets in one folder are not told apart")
    assertEquals("Plugins/Tool", swiftModules(modules.getValue("Package.swift"))["Tool"])
    val scopes = mapOf("a.swift" to "let x = 1\nlet error = 0\nstruct Pair<A, B> { init(_ a: Int) {} }\nenum E: Error { case bad }\nfunc demo() {\n    let x = Pair<Int, Int>(x)\n    do { throw E.bad } catch where error is E { print(error) }\n}\n" +
                                    "#if FLAG /*\nlet ghost = 1\n*/\n#endif\nlet seen = ghost\n")
    assertEquals("a.swift:1", place(click(scopes, "a.swift", "Pair<Int, Int>(x)", "(x")).let { place(click(scopes, "a.swift", "Int>(x)", "x")) }, "a name is not seen in its own value")
    assertEquals("a.swift:7", place(click(scopes, "a.swift", "where error is E", "error")))
    assertEquals("a.swift:7", place(click(scopes, "a.swift", "print(error)", "error")))
    assertTrue(click(scopes, "a.swift", "let seen = ghost", "ghost") !is Resolution.Exact, "a comment that starts on a condition's line is a comment")
    val cast = mapOf("a.swift" to "struct S { func m() {} }\nfunc make() throws -> Any { S() }\nfunc demo() {\n    if let v = try? make() as S { v.m() }\n}\n")
    assertEquals("a.swift:1", place(click(cast, "a.swift", "v.m()", "m")))
  }

  @Test
  fun `Codex on 02b9d1fd61 - a comment before generic arguments, local functions of one name, locals under a condition, a composition, a manifest's raw path`() {
    val commented = mapOf("a.swift" to "struct Pair<A, B> {}\nfunc f(_ x: Bool) {}\nfunc f(_ x: Bool, _ y: Bool) {}\nfunc demo(_ x: Any) { f(x is Pair /* comment */ <Int, Int> ? true : false) }\n")
    assertTrue(click(commented, "a.swift", "f(x is Pair", "f") is Resolution.Candidates, "a generic type or two comparisons: the arguments are not counted")
  }

  @Test
  fun `local functions of one name are told apart by their labels or listed`() {
    val locals = mapOf("a.swift" to "func f(z: Int) {}\nfunc demo() {\n    func f(x: Int) {}\n    func f(y: Int) {}\n    f(x: 1)\n    f(y: 2)\n    f(w: 3)\n    func one() {}\n    one()\n}\n")
    assertEquals("a.swift:3", place(click(locals, "a.swift", "f(x: 1)", "f")), "the labels tell two local functions apart")
    assertEquals("a.swift:4", place(click(locals, "a.swift", "f(y: 2)", "f")))
    assertEquals(2, (click(locals, "a.swift", "f(w: 3)", "f") as Resolution.Candidates).total)
    assertEquals("a.swift:8", place(click(locals, "a.swift", "one()\n}", "one")))
    val same = mapOf("a.swift" to "func demo() {\n    func f(_ x: Int) {}\n    func f(_ y: String) {}\n    f(1)\n}\n")
    assertEquals(2, (click(same, "a.swift", "f(1)", "f") as Resolution.Candidates).total)
  }

  @Test
  fun `a local name declared in two branches of a condition is a list`() {
    val branches = mapOf("a.swift" to "struct A { func run() {} }\nstruct B { func run() {} }\nlet value = A()\nfunc demo(flag: Int) {\n#if FLAG\n    let value = A()\n    let only = 1\n#else\n    let value = B()\n#endif\n    print(value, only)\n    value.run()\n" +
                                      "    let flag = flag\n    print(flag)\n}\n#if FLAG\nfunc whole(p: Int) { let inside = p; print(inside) }\n#endif\n")
    val either = click(branches, "a.swift", "print(value, only)", "value") as Resolution.Candidates
    assertEquals(listOf(3, 6, 9), either.targets.map { it.decl.line }.sorted(), "which branch is built is not known, nor whether one of them always is: the file's own of that name is listed too")
    assertTrue(click(branches, "a.swift", "print(value, only)", "only").let { it is Resolution.Candidates && it.total == 1 && it.targets[0].decl.line == 7 }, "one branch alone declares it: offered, for without the condition the name is something else")
    assertTrue(click(branches, "a.swift", "value.run()", "run") !is Resolution.Exact, "of which type it is, is not known")
    assertEquals("a.swift:13", place(click(branches, "a.swift", "print(flag)", "flag")), "a local name over a parameter is the local one")
    assertEquals("a.swift:17", place(click(branches, "a.swift", "print(inside)", "inside")), "inside a function that stands under a condition whole, its names are its own")
    assertEquals("a.swift:17", place(click(branches, "a.swift", "let inside = p", "p")))
  }

  @Test
  fun `a composition of protocols is not its first one`() {
    val composed = mapOf("a.swift" to "protocol P {}\nextension P { func act(_ value: Int) {} }\nprotocol Q { func act(_ value: String) }\ntypealias Both = P & Q\nfunc demo<T: P & Q>(_ value: any P & Q, _ other: Both, _ third: T) { value.act(\"text\"); other.act(\"text\"); third.act(\"t\") }\n" +
                                      "struct S: P & Q { func act(_ value: String) {}\n  func own() {} }\nfunc use(_ s: S) { s.own() }\n")
    for (at in listOf("value.act(", "other.act(", "third.act(")) assertTrue(click(composed, "a.swift", at, "act") !is Resolution.Exact, "a composition is not its first type: $at")
    assertEquals("a.swift:7", place(click(composed, "a.swift", "s.own()", "own")), "what a type conforms to may still be written with &")
  }

  @Test
  fun `a manifest path that is stated and not read is no default path`() {
    val raw = "let package = Package(name: \"P\", targets: [.target(name: \"Core\", path: #\"/tmp/outside\"#), .target(name: \"Made\", path: \"a\\(b)\"), .target(name: \"Var\", path: folder), .target(name: \"Plain\")])\n"
    assertEquals(mapOf("Plain" to "Sources/Plain"), swiftModules(raw), "a path that is stated and not read is no default path")
  }

  @Test
  fun `Codex on 2897e09082 - a local under a condition over another name, a composition with a value, a path put together, local functions in two blocks, an extension named with its module`() {
    val over = mapOf("a.swift" to "struct A { func run() {} }\nstruct B { func run() {} }\nlet top = A()\nfunc demo(_ value: A) {\n#if FLAG\n    let value = B()\n    let top = B()\n    let lone = B()\n#elseif OTHER\n    print(lone)\n#endif\n    print(value)\n    value.run()\n    print(top)\n    lone.run()\n}\n")
    assertEquals(listOf(4, 6), (click(over, "a.swift", "print(value)", "value") as Resolution.Candidates).targets.map { it.decl.line }.sorted(), "without the flag it is the parameter")
    assertTrue(click(over, "a.swift", "value.run()", "run") !is Resolution.Exact)
    assertEquals(listOf(3, 7), (click(over, "a.swift", "print(top)", "top") as Resolution.Candidates).targets.map { it.decl.line }.sorted(), "without the flag it is the file's")
    assertTrue(click(over, "a.swift", "print(lone)", "lone").let { it is Resolution.Candidates && it.total == 1 }, "nothing else is called so in the roots: offered")
  }

  @Test
  fun `a type that is stated and not read is not replaced by the value's`() {
    val composed = mapOf("a.swift" to "protocol P {}\nprotocol Q {}\nextension P { var tag: Int { 1 } }\nstruct S: P, Q { var tag: String { \"S\" } }\nfunc demo() {\n    let value: any P & Q = S()\n    print(value.tag)\n    let plain: S = S()\n    print(plain.tag)\n}\n")
    assertTrue(click(composed, "a.swift", "value.tag", "tag") !is Resolution.Exact, "a type that is stated and not read is not replaced by the value's")
    assertEquals("a.swift:4", place(click(composed, "a.swift", "plain.tag", "tag")))
  }

  @Test
  fun `a manifest value put together is not its first part`() {
    val joined = "let package = Package(name: \"P\", targets: [.target(name: \"Core\", path: \"Sources/Decoy\" + \"Suffix\"), .target(name: \"A\" + \"B\"), .target(name: \"Last\", path: \"L\")])\n"
    assertEquals(mapOf("Last" to "L"), swiftModules(joined), "a value put together is not its first part")
  }

  @Test
  fun `local functions of one name in two blocks are each their block's`() {
    val blocks = mapOf("a.swift" to "func demo() {\n    func work() {}\n    do {\n        func work() {}\n        work()\n    }\n    work()\n}\n")
    assertEquals("a.swift:4", place(click(blocks, "a.swift", "work()\n    }", "work")), "the inner block's own")
    assertEquals("a.swift:2", place(click(blocks, "a.swift", "work()\n}", "work")))
  }

  @Test
  fun `an extension named with its module is the module's type`() {
    val qualified = mapOf(
      "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\"), .target(name: \"App\")])\n",
      "Sources/Core/S.swift" to "public struct S {\n    public var v = 1\n    public struct In {}\n}\n",
      "Sources/App/e.swift" to "import Core\n\nextension Core.S {\n    func inspect() { _ = self; _ = self.v }\n}\nextension Core.S.In {\n    func deep() { _ = self }\n}\nextension Core.Nope {\n    func none() { _ = self }\n}\n",
    )
    assertEquals("Sources/Core/S.swift:1", place(click(qualified, "Sources/App/e.swift", "{ _ = self; _", "self")))
    assertEquals("Sources/Core/S.swift:2", place(click(qualified, "Sources/App/e.swift", "self.v }", "v")))
    assertEquals("Sources/Core/S.swift:3", place(click(qualified, "Sources/App/e.swift", "func deep() { _ = self }", "self")))
    assertTrue(click(qualified, "Sources/App/e.swift", "func none() { _ = self }", "self") !is Resolution.Exact)
  }

  @Test
  fun `Codex on b8e6ade0d4 - a local under a condition over a name of Swift's own is not opened`() {
    val files = mapOf("a.swift" to "func demo() {\n#if CUSTOM_PRINT\n    func print(_ value: String) {}\n#endif\n    print(\"hello\")\n}\n")
    val found = click(files, "a.swift", "print(\"hello\")", "print")
    assertTrue(found is Resolution.Candidates && found.total == 1, "without the condition it is Swift's own: $found")
  }

  @Test
  fun `Codex on b8e6ade0d4 - a type another module does not make public is not reached through an extension named with the module`() {
    val files = mapOf(
      "Package.swift" to "let package = Package(name: \"P\", targets: [.target(name: \"Core\"), .target(name: \"App\")])\n",
      "Sources/Core/T.swift" to "struct Hidden {\n    public struct Inner {}\n    public var value: Int { 1 }\n}\n",
      "Sources/App/e.swift" to "import Core\n\nextension Core.Hidden.Inner {\n    func inspect() { _ = self }\n}\nextension Core.Hidden {\n    func inspectValue() { _ = self.value }\n}\n",
    )
    assertTrue(click(files, "Sources/App/e.swift", "func inspect() { _ = self }", "self") !is Resolution.Exact)
    assertTrue(click(files, "Sources/App/e.swift", "self.value }", "value") !is Resolution.Exact)
  }

  @Test
  fun `Codex on 0eb0df3921 - a local under a condition in a file that imports from outside is offered, not opened`() {
    val files = mapOf("a.swift" to "import External\n\nfunc demo() {\n#if LOCAL_PING\n    func ping() {}\n#endif\n    ping()\n}\n", "b.swift" to "func demo() {\n#if LOCAL_PING\n    func ping() {}\n#endif\n    ping()\n}\n")
    val found = click(files, "a.swift", "ping()\n}", "ping")
    assertTrue(found is Resolution.Candidates && found.total == 1, "without the condition it may be the imported module's: $found")
    val alone = click(files, "b.swift", "ping()\n}", "ping")
    assertTrue(alone is Resolution.Candidates && alone.total == 1, "with nothing imported it may still be one of Swift's own (unsafeDowncast): $alone")
  }
}
