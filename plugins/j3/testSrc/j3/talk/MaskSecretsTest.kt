package j3.talk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What [maskSecrets] takes out of settings that somebody pasted, and what it leaves. */
class MaskSecretsTest {
  @Test
  fun `the value of a secret goes, in JSON, YAML, env files and code`() {
    val value = "hunter2-Private"
    for (text in listOf(
      """{"password":"$value"}""", """{"user": "a", "db_password" : "$value", "port": 5}""", """{"apiKey":"$value"}""", """{"client_secret": "$value"}""", """{"accessToken":'$value'}""",
      "{\n  \"password\":\n    \"$value\"\n}", """{\"password\":\"$value\",\"a\":1}""", """["x", {"private_key": "$value"}]""", """{"password": "a \" $value"}""",
      "password: $value", "  - password: $value", "db:\n  password: \"$value\"\n  port: 5", "\"password\": $value", "password: |\n  $value\n  more $value\nport: 5", "+  api_key: $value", "{user: a, password: '$value'}", "{password: $value}",
      "API_TOKEN=$value", "export DB_PASSWORD=\"$value\"", "DB_PASS=$value", "AWS_SECRET_ACCESS_KEY=$value", "SSH_PASSPHRASE='$value'",
      """{"pwd":"$value"}""", """{"pass":"$value"}""", """{"secrets":["$value", "b $value"], "a": 1}""", "{\"passwords\": [\n  \"$value\"\n]}", "private_key: $value", "db_pass=$value", "const privateKey = \"$value\"", "val apiToken = '$value'",
      "password: |\n  first\n\n  $value\nport: 5", "password: |\r\n  $value\r\nport: 5", """{\"password\":\"first\\\\second $value\"}""",
      "'password' => '$value',", "login({ password: \"$value\" })",
    )) {
      val masked = maskSecrets(text)
      assertFalse(value in masked, "$text -> $masked")
      assertEquals(masked, maskSecrets(masked), "masked once is masked: $text")
      assertEquals(text.count { it == '\n' }, masked.count { it == '\n' }, text)
    }
    assertEquals("""{"user": "a", "db_password" : "…", "port": 5}""", maskSecrets("""{"user": "a", "db_password" : "$value", "port": 5}"""))
  }

  @Test
  fun `ordinary text stays as it is`() {
    for (text in listOf(
      "The password must have ten characters.", "Reset your password: open Settings and press Reset.".replace(": open", " and open"), "The field \"password\" is required.", """{"password": {"type": "string", "minLength": 8}}""", """{"password": null, "token": ""}""",
      """{"max_tokens": 4096, "tokens": 12, "prompt_tokens": 5}""", """{"tokenizer": "bpe", "token_type": "bearer", "passwordPolicy": "strong", "secretName": "db"}""", "{ password: string; token: Token }", "login({ password: password, token: options.token })",
      """{"description": "Asks for the password: ten characters"}""", "PWD=/work/shop", "compass=1", """{"compass":"north","designTokens":"colors","tokens":["the","cart"]}""", """{"pwd":"/work/shop","pass":true}""", "private keys: none of them is here", "port: 5\n\npassword reset is on the page",
      "Unexpected token: }", "I passed the token, thanks.", """["password", "token"]""", "\"password\", \"token\" and \"secret\" are names",
      "The checkout takes 4 s.\nThe tax lookup takes 3 s.", "key: value", "by_pass_rate: 4",
    )) assertEquals(text, maskSecrets(text))
  }

  @Test
  fun `a long text is masked in time`() {
    val texts = listOf("\\\\".repeat(60_000) + "x", "password: |\n" + "  value\n".repeat(30_000), """{"password":"""" + "a\\\"".repeat(60_000) + "\"}", """{\\"password\\":\\"""" + "ab".repeat(60_000), "\"password\"".repeat(20_000), "{".repeat(50_000), " ".repeat(50_000) + "x", "{" + " ".repeat(50_000))
    for (each in texts) {
      val from = System.nanoTime()
      maskSecrets(each)
      assertTrue(System.nanoTime() - from < 3_000_000_000, "${each.take(20)} took ${(System.nanoTime() - from) / 1_000_000} ms")
    }
    val text = "{\"a\": \"" + "x\\\"".repeat(40_000) + "\"} " + "password ".repeat(20_000) + "\"pass".repeat(10_000)
    val from = System.nanoTime()
    maskSecrets(text)
    assertTrue(System.nanoTime() - from < 5_000_000_000)
  }
}
