package j3.code.php

import j3.code.U
import j3.code.indexOfTexts
import j3.code.runUsages
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Usages of the symbols the click table lands on: what is certain clicks back to the symbol, and no use that does is missed. */
class PhpUsagesTest {
  private val service = "src/Orders/Service.php"
  private val order = "src/Orders/Order.php"
  private val status = "src/Orders/Status.php"
  private val base = "src/Store/BaseRepo.php"
  private val sql = "src/Store/SqlRepo.php"
  private val logs = "src/Support/Logs.php"
  private val helpers = "src/Support/helpers.php"
  private val index = "public/index.php"
  private val tests = "tests/ServiceTest.php"
  private val multi = "legacy/multi.php"
  private val d = "$"

  private val table = listOf(
    U(service, "use App\\Store\\Repo;", "Repo", 3, 0),
    U(service, "SqlRepo as Sql};", "SqlRepo", 5, 0),
    U(service, "use function App\\Support\\helper;", "helper", 5, 0),
    U(service, "plural as many};", "plural", 2, 0),
    U(service, "use const App\\Support\\VERSION;", "VERSION", 2, 0),
    U(service, "use Acme\\Lib\\Client;", "Client", 2, 0),
    U(service, "#[Audited(level: 2)]", "Audited", 1, 0),
    U(service, "place(Order ${d}o)", "Order", 15, 0),
    U(service, "${d}this->repo->save(${d}o);", "save", 1, 1),
    U(service, "${d}this->repo->save(${d}o);", "repo", 2, 0),
    U(service, "${d}this->repo->save(${d}o);", "this", 6, 0),
    U(service, "${d}this->repo->save(${d}o);", "${d}o", 4, 0),
    U(service, "${d}o->total() > self::LIMIT", "total", 4, 0),
    U(service, "${d}o->total() > self::LIMIT", "LIMIT", 3, 0),
    U(service, "${d}this->fallback->save(${d}o);", "save", 2, 1),
    U(service, "${d}this->fallback->save(${d}o);", "fallback", 1, 0),
    U(service, "${d}this->client->send(helper(), VERSION);", "send", 1, 0),
    U(service, "${d}label = ${d}o->status()->label();", "label()", 2, 0),
    U(service, "${d}label = ${d}o->status()->label();", "status", 1, 0),
    U(service, "echo slug(${d}label), many('order'), strlen(${d}label);", "slug", 2, 0),
    U(service, "strlen(${d}label);", "${d}label", 2, 0),
    U(service, "=> ${d}this->repo->find(${d}id), ${d}ids);", "find", 1, 0),
    U(service, "find(${d}id), ${d}ids);", "${d}id)", 1, 0),
    U(service, "find(${d}id), ${d}ids);", "${d}ids", 1, 0),
    U(service, "return ${d}one->total() + count(${d}found);", "${d}found", 5, 0),
    U(service, "return ${d}one->total() + count(${d}found);", "${d}one", 1, 0),
    U(service, "${d}each(${d}order);", "${d}order", 1, 0),
    U(service, "${d}each(${d}order);", "${d}each", 1, 0),
    U(service, "${d}repo->save(new Order(1));", "save", 2, 1),
    U(service, "${d}made = BaseRepo::make();", "make", 1, 0),
    U(service, "${d}made = BaseRepo::make();", "BaseRepo", 4, 0),
    U(service, "Sql::TABLE", "TABLE", 2, 0),
    U(service, "Status::Paid->label()", "Paid", 2, 0),
    U(service, "Status::Paid->label()", "Status", 5, 0),
    U(service, "throw ${d}e;", "${d}e", 1, 0),
    U(service, "public static function boot(): self", "boot", 1, 0),
    U(sql, "use Logs;", "Logs", 2, 0),
    U(sql, "${d}this->log('save');", "log", 1, 0),
    U(sql, "${d}this->touch();", "touch", 1, 0),
    U(sql, "return parent::save(${d}order);", "save", 1, 1),
    U(sql, "return self::${d}cache[${d}id] ?? null;", "cache", 2, 0),
    U(base, "${d}this->writes++;", "writes", 1, 0),
    U(base, "[${d}order->id] = ${d}order;", "id", 1, 0),
    U(logs, "${d}this->lines[] = ${d}line;", "lines", 1, 0),
    U(helpers, "${d}clean = strtolower(${d}text);", "${d}text", 1, 0),
    U(helpers, "return str_replace(' ', '-', ${d}clean);", "${d}clean", 1, 0),
    U(helpers, "${d}sum = ${d}first + ${d}second;", "${d}first", 1, 0),
    U(helpers, "=> ${d}v * 2 + ${d}sum;", "${d}sum", 3, 0),
    U(helpers, "=> ${d}v * 2 + ${d}sum;", "${d}v", 1, 0),
    U(helpers, "${d}handler->seed() +", "seed", 1, 0),
    U(helpers, "return ${d}this->seed; }", "seed", 1, 0),
    U(helpers, "+ ${d}calls + helper();", "${d}calls", 2, 0),
    U(status, "self::Open => 'Open',", "Open", 2, 0),
    U(order, "return array_sum(${d}this->items);", "items", 1, 0),
    U(order, "{ return ${d}this->status; }", "status", 1, 0),
    U(index, "and ${d}order here</p>", "${d}order", 3, 0),
    U(index, "<?= helper() + ${d}n ?>", "${d}n", 1, 0),
    U(tests, "${d}service->place(new Order(3));", "place", 1, 1),
    U(tests, "namespace\\check(${d}service);", "check", 1, 0),
    U(multi, "${d}mine->run();", "run", 1, 0),
    U(multi, "A\\build()->run();", "build", 1, 0),
    U(service, "${d}this->repo->save(${d}o);", "save", 1, 1),
    // N11: members a class's doc comment declares.
    U("src/Models/Profile.php", "${d}user->touch();", "touch", 1, 0),
    U("src/Models/Profile.php", "findByEmail(${d}user->email)", "email", 2, 0),
  )

  @Test
  fun `the usages table`() {
    assertTrue(table.size >= 30, "at least 30 symbols")
    val shop = indexOfTexts(PHP_ROOT, PHP_SHOP) { PhpParser }
    runUsages("php", listOf(shop), table, mapOf(PHP_ROOT to PHP_SHOP), PhpParser, PhpRules)
  }
}
