package j3.code.php

/** The root of the PHP fixture project. */
internal const val PHP_ROOT = "/p/shop"

/** The PHP fixture project: path to text, so no test reads the disk. */
internal val PHP_SHOP: Map<String, String> = mapOf(
  "composer.json" to """
    {
      "name": "example/shop",
      "autoload": {"psr-4": {"App\\": "src/"}, "files": ["src/Support/helpers.php"]},
      "autoload-dev": {"psr-4": {"Tests\\": "tests/"}}
    }
  """.trimIndent() + "\n",

  "src/Store/Repo.php" to """
    <?php
    namespace App\Store;

    use App\Orders\Order;

    interface Repo
    {
        public function save(Order ${'$'}order): bool;

        public function find(int ${'$'}id): ?Order;
    }
  """.trimIndent() + "\n",

  "src/Store/BaseRepo.php" to """
    <?php
    namespace App\Store;

    use App\Orders\Order;

    abstract class BaseRepo
    {
        public const TABLE = 'orders';
        protected static array ${'$'}cache = [];
        protected int ${'$'}writes = 0;

        public function save(Order ${'$'}order): bool
        {
            ${'$'}this->writes++;
            static::${'$'}cache[${'$'}order->id] = ${'$'}order;
            return true;
        }

        protected function touch(): void {}

        public static function make(): static { return new static(); }
    }
  """.trimIndent() + "\n",

  "src/Store/SqlRepo.php" to """
    <?php
    namespace App\Store;

    use App\Orders\Order;
    use App\Support\Logs;

    class SqlRepo extends BaseRepo implements Repo
    {
        use Logs;

        public function save(Order ${'$'}order): bool
        {
            ${'$'}this->log('save');
            ${'$'}this->touch();
            return parent::save(${'$'}order);
        }

        public function find(int ${'$'}id): ?Order
        {
            return self::${'$'}cache[${'$'}id] ?? null;
        }
    }
  """.trimIndent() + "\n",

  "src/Support/Logs.php" to """
    <?php
    namespace App\Support;

    trait Logs
    {
        private array ${'$'}lines = [];

        public function log(string ${'$'}line): void
        {
            ${'$'}this->lines[] = ${'$'}line;
        }
    }
  """.trimIndent() + "\n",

  "src/Support/helpers.php" to """
    <?php
    namespace App\Support;

    const VERSION = '1.2';

    define('LEGACY_MODE', true);

    function helper(): int { return 1; }

    function slug(string ${'$'}text): string
    {
        ${'$'}clean = strtolower(${'$'}text);
        return str_replace(' ', '-', ${'$'}clean);
    }

    function plural(string ${'$'}word): string { return ${'$'}word . 's'; }

    function tally(array ${'$'}rows): int
    {
        static ${'$'}calls = 0;
        ${'$'}calls++;
        [${'$'}first, ${'$'}second] = ${'$'}rows;
        ${'$'}sum = ${'$'}first + ${'$'}second;
        ${'$'}double = static fn(int ${'$'}v): int => ${'$'}v * 2 + ${'$'}sum;
        ${'$'}handler = new class(${'$'}sum) extends \ArrayObject {
            public function __construct(private int ${'$'}seed) {}
            public function seed(): int { return ${'$'}this->seed; }
        };
        return ${'$'}double(${'$'}sum) + ${'$'}handler->seed() + ${'$'}calls + helper();
    }
  """.trimIndent() + "\n",

  "src/Orders/Audited.php" to """
    <?php
    namespace App\Orders;

    #[\Attribute]
    final class Audited
    {
        public function __construct(public int ${'$'}level = 1) {}
    }
  """.trimIndent() + "\n",

  "src/Orders/Status.php" to """
    <?php
    namespace App\Orders;

    enum Status: string
    {
        case Open = 'open';
        case Paid = 'paid';

        public function label(): string
        {
            return match (${'$'}this) {
                self::Open => 'Open',
                Status::Paid => 'Paid',
            };
        }
    }
  """.trimIndent() + "\n",

  "src/Orders/Order.php" to """
    <?php
    namespace App\Orders;

    final class Order
    {
        public function __construct(
            public readonly int ${'$'}id,
            public Status ${'$'}status = Status::Open,
            private array ${'$'}items = [],
        ) {}

        public function total(): int
        {
            return array_sum(${'$'}this->items);
        }

        public function status(): Status { return ${'$'}this->status; }
    }
  """.trimIndent() + "\n",

  "src/Orders/Service.php" to """
    <?php
    namespace App\Orders;

    use App\Store\Repo;
    use App\Store\{BaseRepo, SqlRepo as Sql};
    use function App\Support\helper;
    use function App\Support\{slug, plural as many};
    use const App\Support\VERSION;
    use Acme\Lib\Client;
    use Acme\Lib\Missing;
    use Psr\Log\LoggerInterface;

    /**
     * Places orders. The Repo named in this comment is no code.
     */
    #[Audited(level: 2)]
    final class Service
    {
        const LIMIT = 5;

        /** @var Sql */
        private ${'$'}fallback;

        private ?LoggerInterface ${'$'}logger = null;

        public function __construct(private Repo ${'$'}repo, private ?Client ${'$'}client = null) {}

        public function place(Order ${'$'}o): void
        {
            ${'$'}this->repo->save(${'$'}o);
            if (${'$'}o->total() > self::LIMIT) {
                ${'$'}this->fallback->save(${'$'}o);
            }
            ${'$'}this->client->send(helper(), VERSION);
            ${'$'}this->logger->info('placed');
            ${'$'}label = ${'$'}o->status()->label();
            echo slug(${'$'}label), many('order'), strlen(${'$'}label);
        }

        public function all(array ${'$'}ids): array
        {
            ${'$'}found = array_map(fn(int ${'$'}id) => ${'$'}this->repo->find(${'$'}id), ${'$'}ids);
            ${'$'}each = function (Order ${'$'}one) use (${'$'}found) {
                return ${'$'}one->total() + count(${'$'}found);
            };
            foreach (${'$'}found as ${'$'}key => ${'$'}order) {
                ${'$'}each(${'$'}order);
            }
            /** @var Order ${'$'}first */
            ${'$'}first = reset(${'$'}found);
            ${'$'}first->total();
            ${'$'}x = pick();
            ${'$'}x->save(${'$'}first);
            return ${'$'}found;
        }

        public static function boot(): self
        {
            ${'$'}repo = new Sql();
            ${'$'}repo->save(new Order(1));
            ${'$'}made = BaseRepo::make();
            echo BaseRepo::TABLE, Sql::TABLE, static::LIMIT, Status::Paid->label();
            try {
                return new self(${'$'}repo);
            } catch (\RuntimeException | Missing ${'$'}e) {
                throw ${'$'}e;
            }
        }
    }
  """.trimIndent() + "\n",

  "public/index.php" to """
    <!doctype html>
    <html>
    <body>
    <h1>class Fake {}</h1>
    <?php
    require __DIR__ . '/../vendor/autoload.php';

    use App\Orders\Service;
    use App\Orders\Order;
    use function App\Support\helper;

    ${'$'}service = Service::boot();
    ${'$'}order = new Order(7);
    ${'$'}service->place(${'$'}order);
    ${'$'}order->total();
    ${'$'}banner = <<<HTML
      <p>function nope() {} and ${'$'}order here</p>
      HTML;
    ${'$'}raw = <<<'TXT'
    function alsoNope() {}
    TXT;
    ${'$'}note = 'a ${'$'}order in single quotes';
    ?>
    <ul>
    <?php foreach ([1, 2] as ${'$'}n): ?>
      <li><?= helper() + ${'$'}n ?> of <?= \App\Orders\Service::LIMIT ?></li>
    <?php endforeach; ?>
    </ul>
    <?php if (LEGACY_MODE) { echo render(${'$'}banner, ${'$'}raw, ${'$'}note); } ?>
    </body>
    </html>
  """.trimIndent() + "\n",

  "tests/ServiceTest.php" to """
    <?php
    namespace Tests;

    use App\Orders\{Order, Service};
    use App\Store\SqlRepo;

    class ServiceTest
    {
        public function testPlace(): void
        {
            ${'$'}service = new Service(new SqlRepo());
            ${'$'}service->place(new Order(3));
            ${'$'}this->assertTrue(true);
            namespace\check(${'$'}service);
        }
    }

    function check(Service ${'$'}s): void {}
  """.trimIndent() + "\n",

  "legacy/multi.php" to """
    <?php
    namespace Legacy\A {
        class Tool { public function run(): int { return 1; } }
        function build(): Tool { return new Tool(); }
    }

    namespace Legacy\B {
        use Legacy\A;
        class Tool { public function run(): int { return 2; } }
        function demo(): void {
            ${'$'}mine = new Tool();
            ${'$'}mine->run();
            ${'$'}theirs = new A\Tool();
            ${'$'}theirs->run();
            A\build()->run();
        }
    }
  """.trimIndent() + "\n",

  "legacy/lists.php" to """
    <?php
    class Pen { public function stamp(): int { return 1; } }
    class Ink { public function stamp(): int { return 2; } }

    function refill(Pen ${'$'}pen): int {
        ${'$'}spare = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, [${'$'}pen]];
        return ${'$'}pen->stamp() + count(${'$'}spare);
    }

    function swap(Pen ${'$'}pen, bool ${'$'}dry): int {
        if (${'$'}dry) [${'$'}pen] = [new Ink];
        return ${'$'}pen->stamp() * 2;
    }
  """.trimIndent() + "\n",

  // N11: what phpactor reads of a class's doc comment: `@property` and `@method`.
  "src/Models/User.php" to """
    <?php
    namespace App\Models;

    /**
     * A user of the shop.
     *
     * @property string ${'$'}email
     * @property-read int ${'$'}id
     * @method static User findByEmail(string ${'$'}email)
     * @method void touch()
     */
    final class User
    {
        public function displayName(): string { return ''; }
    }
  """.trimIndent() + "\n",

  "src/Models/Profile.php" to """
    <?php
    namespace App\Models;

    class Profile
    {
        public function show(User ${'$'}user): string
        {
            ${'$'}user->touch();
            User::findByEmail(${'$'}user->email)->displayName();
            return ${'$'}user->email . ${'$'}user->id . ${'$'}user->missing;
        }
    }
  """.trimIndent() + "\n",

  "src/Support/gen.php" to "<?php\n/** @generated */\nnamespace App\\Support;\n\nfunction generated(): int { return 1; }\n",

  "vendor/acme/lib/composer.json" to "{\"name\": \"acme/lib\", \"autoload\": {\"psr-4\": {\"Acme\\\\Lib\\\\\": \"src/\"}}}\n",
  "vendor/acme/lib/src/Client.php" to "<?php\nnamespace Acme\\Lib;\n\nclass Client\n{\n    public function send(int \$code, string \$version): bool { return true; }\n}\n",
)
