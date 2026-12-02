package j3.code.php

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.IndexLimits
import j3.code.N
import j3.code.O
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.runClicks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhpClicksTest {
  private val service = "src/Orders/Service.php"
  private val order = "src/Orders/Order.php"
  private val status = "src/Orders/Status.php"
  private val repo = "src/Store/Repo.php"
  private val base = "src/Store/BaseRepo.php"
  private val sql = "src/Store/SqlRepo.php"
  private val logs = "src/Support/Logs.php"
  private val helpers = "src/Support/helpers.php"
  private val client = "vendor/acme/lib/src/Client.php"
  private val index = "public/index.php"
  private val tests = "tests/ServiceTest.php"
  private val multi = "legacy/multi.php"
  private val lists = "legacy/lists.php"
  private val user = "src/Models/User.php"
  private val profile = "src/Models/Profile.php"
  private val d = "$"

  private val table = listOf(
    // src/Orders/Service.php: what it imports
    Click(service, "use App\\Store\\Repo;", "Repo", E(repo, "interface Repo")),
    Click(service, "SqlRepo as Sql};", "SqlRepo", E(sql, "class SqlRepo extends")),
    Click(service, "use function App\\Support\\helper;", "helper", E(helpers, "function helper()")),
    Click(service, "plural as many};", "plural", E(helpers, "function plural(")),
    Click(service, "use const App\\Support\\VERSION;", "VERSION", E(helpers, "const VERSION")),
    Click(service, "use Acme\\Lib\\Client;", "Client", E(client, "class Client")),
    Click(service, "use Acme\\Lib\\Missing;", "Missing", N),
    Click(service, "use Psr\\Log\\LoggerInterface;", "LoggerInterface", O("Psr\\Log\\LoggerInterface")),
    Click(service, "#[Audited(level: 2)]", "Audited", E("src/Orders/Audited.php", "final class Audited")),
    Click(service, "#[Audited(level: 2)]", "level", N),
    Click(service, "The Repo named in this comment", "Repo", N),
    // its members and their types
    Click(service, "private Repo ${d}repo, private", "Repo", E(repo, "interface Repo")),
    Click(service, "private ?Client ${d}client", "Client", E(client, "class Client")),
    Click(service, "private ?LoggerInterface ${d}logger", "LoggerInterface", O("Psr\\Log\\LoggerInterface")),
    Click(service, "place(Order ${d}o)", "Order", E(order, "final class Order")),
    Click(service, "${d}this->repo->save(${d}o);", "save", E(repo, "public function save(Order ${d}order): bool;")),
    Click(service, "${d}this->repo->save(${d}o);", "repo", E(service, "public function __construct(private Repo ${d}repo")),
    Click(service, "${d}this->repo->save(${d}o);", "this", E(service, "final class Service")),
    Click(service, "${d}this->repo->save(${d}o);", "${d}o", E(service, "public function place(Order ${d}o)")),
    Click(service, "${d}o->total() > self::LIMIT", "total", E(order, "public function total()")),
    Click(service, "${d}o->total() > self::LIMIT", "LIMIT", E(service, "const LIMIT = 5")),
    Click(service, "${d}o->total() > self::LIMIT", "self", E(service, "final class Service")),
    Click(service, "${d}this->fallback->save(${d}o);", "save", E(sql, "public function save(Order ${d}order): bool")),
    Click(service, "${d}this->fallback->save(${d}o);", "fallback", E(service, "private ${d}fallback;")),
    Click(service, "${d}this->client->send(helper(), VERSION);", "send", E(client, "public function send(")),
    Click(service, "${d}this->client->send(helper(), VERSION);", "helper", E(helpers, "function helper()")),
    Click(service, "${d}this->client->send(helper(), VERSION);", "VERSION", E(helpers, "const VERSION")),
    Click(service, "${d}this->logger->info('placed');", "info", O("Psr\\Log\\LoggerInterface")),
    Click(service, "${d}label = ${d}o->status()->label();", "label()", E(status, "public function label()")),
    Click(service, "${d}label = ${d}o->status()->label();", "status", E(order, "public function status(): Status")),
    Click(service, "echo slug(${d}label), many('order'), strlen(${d}label);", "slug", E(helpers, "function slug(")),
    Click(service, "echo slug(${d}label), many('order'), strlen(${d}label);", "many", E(helpers, "function plural(")),
    Click(service, "echo slug(${d}label), many('order'), strlen(${d}label);", "strlen", O("strlen")),
    Click(service, "strlen(${d}label);", "${d}label", E(service, "${d}label = ${d}o->status()")),
    // closures, arrow functions and locals
    Click(service, "=> ${d}this->repo->find(${d}id), ${d}ids);", "find", E(repo, "public function find(int ${d}id)")),
    Click(service, "find(${d}id), ${d}ids);", "${d}id)", E(service, "${d}found = array_map(fn(int ${d}id)")),
    Click(service, "find(${d}id), ${d}ids);", "${d}ids", E(service, "public function all(array ${d}ids)")),
    Click(service, "${d}found = array_map(fn", "array_map", O("array_map")),
    Click(service, "return ${d}one->total() + count(${d}found);", "total", E(order, "public function total()")),
    Click(service, "return ${d}one->total() + count(${d}found);", "${d}found", E(service, "${d}found = array_map(")),
    Click(service, "return ${d}one->total() + count(${d}found);", "${d}one", E(service, "${d}each = function (Order ${d}one)")),
    Click(service, "${d}each(${d}order);", "${d}order", E(service, "foreach (${d}found as ${d}key => ${d}order)")),
    Click(service, "${d}each(${d}order);", "${d}each", E(service, "${d}each = function")),
    Click(service, "${d}first->total();", "total", E(order, "public function total()")),
    Click(service, "${d}x->save(${d}first);", "save", C(3, base)),
    Click(service, "${d}x = pick();", "pick", N),
    // statics, constants and enums
    Click(service, "${d}repo = new Sql();", "Sql", E(sql, "class SqlRepo extends")),
    Click(service, "${d}repo->save(new Order(1));", "save", E(sql, "public function save(")),
    Click(service, "${d}made = BaseRepo::make();", "make", E(base, "public static function make()")),
    Click(service, "${d}made = BaseRepo::make();", "BaseRepo", E(base, "abstract class BaseRepo")),
    Click(service, "Sql::TABLE", "TABLE", E(base, "public const TABLE")),
    Click(service, "static::LIMIT", "LIMIT", E(service, "const LIMIT = 5")),
    Click(service, "Status::Paid->label()", "label", E(status, "public function label()")),
    Click(service, "Status::Paid->label()", "Paid", E(status, "case Paid")),
    Click(service, "Status::Paid->label()", "Status", E(status, "enum Status")),
    Click(service, "return new self(${d}repo);", "self", E(service, "final class Service")),
    Click(service, "catch (\\RuntimeException | Missing ${d}e)", "RuntimeException", O("RuntimeException")),
    Click(service, "throw ${d}e;", "${d}e", E(service, "} catch (")),
    Click(service, "public static function boot(): self", "boot", E(service, "public static function boot()")),
    // src/Store
    Click(sql, "class SqlRepo extends BaseRepo implements Repo", "BaseRepo", E(base, "abstract class BaseRepo")),
    Click(sql, "implements Repo", "Repo", E(repo, "interface Repo")),
    Click(sql, "use Logs;", "Logs", E(logs, "trait Logs")),
    Click(sql, "${d}this->log('save');", "log", E(logs, "public function log(")),
    Click(sql, "${d}this->touch();", "touch", E(base, "protected function touch()")),
    Click(sql, "return parent::save(${d}order);", "save", E(base, "public function save(")),
    Click(sql, "return parent::save(${d}order);", "parent", E(base, "abstract class BaseRepo")),
    Click(sql, "return self::${d}cache[${d}id] ?? null;", "cache", E(base, "protected static array ${d}cache")),
    Click(base, "${d}this->writes++;", "writes", E(base, "protected int ${d}writes")),
    Click(base, "[${d}order->id] = ${d}order;", "id", E(order, "public readonly int ${d}id,")),
    Click(base, "return new static();", "static", E(base, "abstract class BaseRepo")),
    Click(logs, "${d}this->lines[] = ${d}line;", "lines", E(logs, "private array ${d}lines")),
    // src/Support/helpers.php
    Click(helpers, "${d}clean = strtolower(${d}text);", "${d}text", E(helpers, "function slug(string ${d}text)")),
    Click(helpers, "return str_replace(' ', '-', ${d}clean);", "${d}clean", E(helpers, "${d}clean = strtolower")),
    Click(helpers, "${d}sum = ${d}first + ${d}second;", "${d}first", E(helpers, "[${d}first, ${d}second] = ${d}rows;")),
    Click(helpers, "=> ${d}v * 2 + ${d}sum;", "${d}sum", E(helpers, "${d}sum = ${d}first")),
    Click(helpers, "=> ${d}v * 2 + ${d}sum;", "${d}v", E(helpers, "${d}double = static fn(int ${d}v)")),
    Click(helpers, "${d}handler->seed() +", "seed", E(helpers, "public function seed()")),
    Click(helpers, "return ${d}this->seed; }", "seed", E(helpers, "public function __construct(private int ${d}seed)")),
    Click(helpers, "extends \\ArrayObject {", "ArrayObject", O("ArrayObject")),
    Click(helpers, "+ ${d}calls + helper();", "helper", E(helpers, "function helper()")),
    Click(helpers, "+ ${d}calls + helper();", "${d}calls", E(helpers, "static ${d}calls = 0;")),
    // src/Orders
    Click(status, "self::Open => 'Open',", "Open", E(status, "case Open")),
    Click(status, "return match (${d}this) {", "this", E(status, "enum Status")),
    Click(order, "public Status ${d}status = Status::Open,", "Open", E(status, "case Open")),
    Click(order, "return array_sum(${d}this->items);", "items", E(order, "private array ${d}items")),
    Click(order, "{ return ${d}this->status; }", "status", E(order, "public Status ${d}status")),
    // public/index.php: HTML around the code, a heredoc, a nowdoc
    Click(index, "${d}service = Service::boot();", "boot", E(service, "public static function boot()")),
    Click(index, "${d}service = Service::boot();", "Service", E(service, "final class Service")),
    Click(index, "${d}service->place(${d}order);", "place", C(1, service)),
    Click(index, "${d}order->total();", "total", E(order, "public function total()")),
    Click(index, "and ${d}order here</p>", "${d}order", E(index, "${d}order = new Order(7);")),
    Click(index, "<p>function nope() {}", "nope", N),
    Click(index, "'a ${d}order in single quotes'", "${d}order", N),
    Click(index, "function alsoNope() {}", "alsoNope", N),
    Click(index, "<h1>class Fake {}</h1>", "Fake", N),
    Click(index, "<?= helper() + ${d}n ?>", "helper", E(helpers, "function helper()")),
    Click(index, "<?= helper() + ${d}n ?>", "${d}n", E(index, "<?php foreach ([1, 2] as ${d}n): ?>")),
    Click(index, "\\App\\Orders\\Service::LIMIT", "LIMIT", E(service, "const LIMIT = 5")),
    Click(index, "\\App\\Orders\\Service::LIMIT", "Service", E(service, "final class Service")),
    Click(index, "if (LEGACY_MODE)", "LEGACY_MODE", C(1, helpers)),
    Click(index, "echo render(${d}banner", "render", N),
    Click(index, "use App\\Orders\\Order;", "Order;", E(order, "final class Order")),
    // tests/ServiceTest.php
    Click(tests, "new Service(new SqlRepo());", "SqlRepo", E(sql, "class SqlRepo extends")),
    Click(tests, "${d}service->place(new Order(3));", "place", E(service, "public function place(")),
    Click(tests, "${d}this->assertTrue(true);", "assertTrue", N),
    Click(tests, "namespace\\check(${d}service);", "check", E(tests, "function check(")),
    Click(tests, "function check(Service ${d}s)", "Service", E(service, "final class Service")),
    // legacy/multi.php: two namespaces in one file
    Click(multi, "${d}mine->run();", "run", E(multi, "class Tool", line = 9)),
    Click(multi, "${d}theirs->run();", "run", E(multi, "class Tool", line = 3)),
    Click(multi, "A\\build()->run();", "run", E(multi, "class Tool", line = 3)),
    Click(multi, "A\\build()->run();", "build", E(multi, "function build()")),
    Click(multi, "${d}mine = new Tool();", "Tool", E(multi, "class Tool", line = 9)),
    Click(multi, "new A\\Tool();", "Tool", E(multi, "class Tool", line = 3)),
    Click(multi, "function build(): Tool", "Tool", E(multi, "class Tool", line = 3)),
    // legacy/lists.php: a value read far into a long list keeps its type; a list given values after an if's head takes it away
    Click(lists, "${d}pen->stamp() + count", "stamp", E(lists, "class Pen")),
    Click(lists, "${d}pen->stamp() * 2", "stamp", C(2, lists)),
    // N11 (src/Models): a class's `@property` and `@method`, as phpactor reads them.
    Click(profile, "${d}user->touch();", "touch", E(user, "* @method void touch()")),
    Click(profile, "User::findByEmail(", "findByEmail", E(user, "* @method static User findByEmail(")),
    Click(profile, "findByEmail(${d}user->email)", "email", E(user, "* @property string ${d}email")),
    Click(profile, "->displayName()", "displayName", E(user, "public function displayName()")),
    Click(profile, "${d}user->id .", "id", E(user, "* @property-read int ${d}id")),
    Click(profile, "${d}user->missing", "missing", N),
  )

  private val shop = indexOfTexts(PHP_ROOT, PHP_SHOP) { PhpParser }

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 75, "at least 75 rows")
    val counts = runClicks("php", listOf(shop), table, PHP_SHOP, PhpParser, PhpRules)
    assertEquals(0, counts["wrong"])
    assertTrue(PHP_SHOP.filterKeys { it.endsWith(".php") }.all { !PhpParser.parse(it.value, it.key).broken }, "every fixture file parses clean")
  }

  @Test
  fun `the generated file and the vendored folder are not in the index`() {
    assertTrue("src/Support/gen.php" !in shop.paths())
    assertTrue(shop.paths().none { it.startsWith("vendor/") })
    assertTrue(shop.named("Client").isEmpty(), "a vendored class is never among the names")
  }

  @Test
  fun `in a worktree the same clicks land in the worktree, and a changed file is the one seen`() {
    val changed = PHP_SHOP.getValue(order).replace("    public function total(): int", "    // The sum of the items.\n    public function total(): int")
    val own = indexOfTexts("/w/t1", PHP_SHOP.filterKeys { !it.endsWith(".php") || it.startsWith("vendor/") } + (order to changed)) { PhpParser }
    val worktree = OverlayIndex("/w/t1", shop, own, shop.paths().filter { it != order }.toSet())
    val files = PHP_SHOP + (order to changed)
    val rows = listOf(
      Click(service, "${d}o->total() > self::LIMIT", "total", E(order, "public function total()", root = "/w/t1", line = 13)),
      Click(service, "${d}this->repo->save(${d}o);", "save", E(repo, "public function save(", root = "/w/t1")),
      Click(service, "${d}this->client->send(helper(), VERSION);", "send", E(client, "public function send(", root = "/w/t1")),
      Click(service, "${d}x->save(${d}first);", "save", C(3, base)),
    )
    runClicks("php", listOf(worktree), rows, files, PhpParser, PhpRules)
    val text = files.getValue(service)
    val found = resolve(listOf(worktree), service, PhpParser.parse(text, service), offsetOf(text, "${d}x->save(${d}first);", "save"), PhpRules, IndexLimits()) as Resolution.Candidates
    assertTrue(found.targets.all { it.root == "/w/t1" }, "no candidate is the main checkout's copy")
  }
}
