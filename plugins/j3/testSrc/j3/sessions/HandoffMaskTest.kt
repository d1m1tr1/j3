package j3.sessions

import j3.talk.maskValues
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The mask of a conversation that goes to another agent session. Every token here is made up. */
class HandoffMaskTest {
  private val mask = handoffMask(emptyList())
  private val key = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQEA7bq2Yk1f0Zt9c4WmXv8d3LpQ\nabcdEFGH0123\n"

  @Test
  fun `the value of a secret goes and the words around it stay`() {
    for ((said, sent) in listOf(
      "The staging key is API_KEY=sk-live-0123456789 Use it for the check." to "The staging key is API_KEY=… Use it for the check.",
      "use ghp_0123456789abcdef0123 for the push" to "use … for the push",
      "curl -H \"Authorization: Bearer abc.DEF-123\" https://host/a" to "curl -H \"Authorization: Bearer …\" https://host/a",
      "Authorization: Basic dXNlcjpwYXNz" to "Authorization: Basic …",
      "Authorization:\n  Bearer abc.DEF-123\nnext" to "Authorization:\n  Bearer …\nnext",
      "Authorization: Digest username=\"x\", response=\"6629fae49393\"" to "Authorization: …",
      "send Bearer abcdefgh1 with it" to "send Bearer … with it",
      "deploy --token abc123 --dry-run" to "deploy --token … --dry-run",
      "API_KEY=abc123 npm run dev" to "API_KEY=… npm run dev",
      "db.password = correct horse battery" to "db.password = …",
      "- password: hunter2 and more" to "- password: …",
      "{\"api_key\": \"abc123\", \"region\": \"eu\"}" to "{\"api_key\": \"…\", \"region\": \"eu\"}",
      "export SECRET='a b c'; ./run" to "export SECRET='…' ./run".replace("' ./", "'; ./"),
      "git clone https://me:pw@host/x.git now" to "git clone https://…@host/x.git now",
      "curl -H 'X-Api-Key: abc123' https://host" to "curl -H 'X-Api-Key: …' https://host",
      "https://host/?token=abc123 opens it" to "https://host/?token=… opens it",
    )) assertEquals(sent, mask(said))
  }

  @Test
  fun `the backtick that closes the code around a secret stays`() {
    for ((said, sent) in listOf(
      "Run `API_KEY=abc123` first." to "Run `API_KEY=…` first.",
      "It is `NPM_TOKEN=abc123`." to "It is `NPM_TOKEN=…`.",
      "(see `password=abc123`), then go" to "(see `password=…`), then go",
      "`deploy --token abc123` and `make`" to "`deploy --token …` and `make`",
      "``DB_PWD=abc123`` is old" to "``DB_PWD=…`` is old",
      "send `Authorization: Basic dXNlcjpwYXNz` with it" to "send `Authorization: Basic …` with it",
      "send `Authorization: abc123xyz` with it" to "send `Authorization: …`",
      "`Authorization: Digest username=\"x\", response=\"66\"` goes" to "`Authorization: …`",
      "`x` then API_KEY=abc123 `y`" to "`x` then API_KEY=… `y`",
      // No code is open there: the backtick can be a part of the secret, and so can one in the middle of it.
      "password=abc123`" to "password=…", "`password=ab`cd12` is it" to "`password=…` is it", "`a`\npassword=abc123`" to "`a`\npassword=…",
      // Codex on 214614598877: nothing behind a backtick in a value in quotes stays.
      "Run `password=\"abc` remaining-secret\"` now" to "Run `password=\"…\"` now", "Run `password=\"abc` remaining-secret" to "Run `password=\"…\"",
      "`curl -H 'X-Api-Key: abc`!'` it" to "`curl -H 'X-Api-Key: …'` it", "`curl -H \"Authorization: Bearer abc`!\"` it" to "`curl -H \"Authorization: Bearer …\"` it",
      "`curl -H 'X-Api-Key: ab` cd'` it" to "`curl -H 'X-Api-Key: …'` it", "`Authorization: ab` cd12` it" to "`Authorization: …`",
    )) assertEquals(sent, mask(said))
  }

  @Test
  fun `text with no secret goes unchanged`() {
    for (said in listOf(
      "Fix the authorization check in the login.\nThen run the tests.", "We need authorization\nand then a second step", "The bearer token is read from the header.",
      "Authorization: fix the role checks first", "the --password flag is optional", "if (token == null) return", "const token = await login()", "val tokens = split(text)",
      "max_tokens = 4096", "API_KEY=\$API_KEY npm test", "token: the value that the server gives", "password = null", "Unexpected token: } in line 4",
      "a key block starts with -----BEGIN PRIVATE KEY----- and has an end line", "  indented\r\n\r\n\ttext  ", "See issue #82, sk-1 and http://host/a?b=c#d", "secrets: none",
    )) assertEquals(said, mask(said))
  }

  @Test
  fun `a private key block goes as one sign, also when its end line is missing`() {
    assertEquals("before\n…\nafter", mask("before\n$key-----END RSA PRIVATE KEY-----\nafter"))
    assertEquals("before\n…", mask("before\n$key"))
    assertEquals("a … b …", mask("a $key-----END RSA PRIVATE KEY----- b $key-----END RSA PRIVATE KEY-----"))
    assertEquals("{\"k\":\"…\"}", mask("{\"k\":\"${key.replace("\n", "\\n")}-----END RSA PRIVATE KEY-----\"}"))
  }

  @Test
  fun `a value that looks like a word, that stands in quotes or that has an escaped space goes whole`() {
    for ((said, sent) in listOf(
      "Bearer \"abc123XYZ\" is it" to "Bearer \"…\" is it", "Bearer\nAbCdEfGhIjKl" to "Bearer\n…", "run --password 'check' now" to "run --password '…' now",
      "password: the red fox" to "password: …", "passphrase: the red fox jumps high" to "passphrase: …", "DB_PWD=fox" to "DB_PWD=…", "PWD=/tmp/a" to "PWD=/tmp/a", "password: the red fox jumps high" to "password: …", "client_secret = is what we said at noon" to "client_secret = …", "password=0" to "password=…", "PASSWORD=correct\\ horse next" to "PASSWORD=… next",
      "Authorization: Digest username=\"a\"" to "Authorization: …",
    )) assertEquals(sent, mask(said))
    assertEquals("…", mask("-----BEGIN PRIVATE KEY-----\nMIIEowIBAAKCAQEA"))
    assertEquals("the --password switch is optional", mask("the --password switch is optional"))
  }

  @Test
  fun `an authorization with a quoted credential goes whole`() {
    assertEquals("Authorization: Bearer \"…\" is it", mask("Authorization: Bearer \"abc123XYZ\" is it"))
    assertEquals("Authorization: Basic '…' is it", mask("Authorization: Basic 'dXNlcjpw YXNz' is it"))
  }

  @Test
  fun `no text makes the mask fail`() {
    assertEquals("the bearer . of it", mask("the bearer . of it"))
    val parts = listOf("bearer", "Bearer", "authorization", "Authorization:", "Basic", "token", "password", "=", ":", " ", "\n", "\r\n", "\"", "'", "\\", ".", "-", "--token", "sk-", "$", "{", "://", "@", "…", "a1", "-----BEGIN PRIVATE KEY-----")
    val random = java.util.Random(82)
    repeat(20_000) { mask((0..random.nextInt(12)).joinToString("") { parts[random.nextInt(parts.size)] }) }
  }

  @Test
  fun `a long line takes no long time`() {
    val began = System.nanoTime()
    for (line in listOf("Authorization:" + " ".repeat(200_000), "Authorization: Digest" + " ".repeat(200_000), "Bearer" + " ".repeat(200_000), "token" + " ".repeat(200_000),
                        "a".repeat(400_000), "token".repeat(80_000), "\"token ".repeat(40_000), "-".repeat(400_000), "password=\"" + "\\a".repeat(200_000), "authorization: digest ".repeat(10_000))) mask(line)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
  }

  @Test
  fun `a title that was cut inside a token hands over no part of it`() {
    val line = "a".repeat(50) + " ghp_0123456789abcdef"
    assertEquals("a".repeat(50) + " …", titleWithoutSecrets(line.take(60), null, emptyList()))
    assertEquals("a".repeat(50) + " …", titleWithoutSecrets(line.take(60), line, emptyList()))
    // Nor of the password of an address, or of a secret of j3's own tools.
    val address = "Look at the page https://robot:hunter2-and-more-of-it-and-more@example.com/x"
    assertEquals("Look at the page https://…", titleWithoutSecrets(address.take(60), null, emptyList()))
    assertEquals("Look at the page https://…@example.com/x", titleWithoutSecrets(address.take(60), address, emptyList()))
    // The first prompt is cut as well.
    val long = "Look at the page https://robot:" + "hunter2".repeat(400) + "@example.com/x"
    assertEquals("Look at the page https://…", titleWithoutSecrets(long.take(60), long.take(2_000), emptyList()))
    val own = "0123456789abcdef0123456789abcdef"
    for (first in listOf(null, "a".repeat(40) + " $own")) assertEquals("a".repeat(40) + " …", titleWithoutSecrets(("a".repeat(40) + " $own").take(60), first, listOf(own)))
    // A title that was not cut keeps its words, and one with another first line is taken as it is.
    assertEquals("Look at sk-1", titleWithoutSecrets("Look at sk-1", null, emptyList()))
    assertEquals("b".repeat(60), titleWithoutSecrets("b".repeat(60), line, emptyList()))
  }

  @Test
  fun `the secrets of j3's tools go as they are`() {
    val secret = "0123456789abcdefABCDEF"
    val said = handoffMask(listOf(secret))("it printed $secret twice: $secret")
    assertEquals("it printed … twice: …", said)
  }

  @Test
  fun `the mask of the values is stable`() {
    for (said in listOf("API_KEY=abc123 go", "Authorization: Bearer abc.DEF-123", "password: x y", "--token abc123 z")) assertEquals(maskValues(said), maskValues(maskValues(said)))
    assertFalse("abc" in maskValues("token:abc"))
  }
}
