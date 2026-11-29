package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.ElicitationContentValue
import com.agentclientprotocol.model.ElicitationPropertySchema
import com.agentclientprotocol.model.ElicitationSchema
import com.agentclientprotocol.model.EnumOption
import com.agentclientprotocol.model.MultiSelectItems
import com.agentclientprotocol.model.TitledMultiSelectItems
import j3.agents.QuestionField
import j3.agents.QuestionOption
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(UnstableApi::class)
class AcpQuestionsTest {
  private val libraries = listOf(
    EnumOption("java.time.Instant", "java.time.Instant", "In the standard library"),
    EnumOption("joda", "Joda-Time"),
  )

  private fun meta(json: String) = Json.parseToJsonElement(json)

  @Test
  fun `Claude's single choice with its custom field is one question`() {
    val schema = ElicitationSchema(
      properties = mapOf(
        "question_0" to ElicitationPropertySchema.StringProperty(title = "Date library", description = "Which one?", oneOf = libraries),
        "question_0_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
      ),
      required = listOf("question_0"),
    )
    assertEquals(
      listOf(QuestionField(
        "question_0", "Date library", "Which one?",
        options = listOf(QuestionOption("java.time.Instant", "java.time.Instant", "In the standard library"), QuestionOption("joda", "Joda-Time")),
        freeText = true, required = true, freeTextId = "question_0_custom",
      )),
      questionFields(schema),
    )
  }

  @Test
  fun `Claude's multiple choice is a question with several answers`() {
    val schema = ElicitationSchema(properties = mapOf(
      "question_0" to ElicitationPropertySchema.StringProperty(title = "Date library", oneOf = libraries),
      "question_1" to ElicitationPropertySchema.ArrayProperty(title = "Targets", items = MultiSelectItems.Titled(TitledMultiSelectItems(listOf(EnumOption("jvm", "JVM"), EnumOption("js", "JS"))))),
      "question_1_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
    ))
    val fields = questionFields(schema)
    assertEquals(listOf("question_0", "question_1"), fields.map { it.id })
    assertEquals(QuestionField("question_0", "Date library", options = listOf(QuestionOption("java.time.Instant", "java.time.Instant", "In the standard library"), QuestionOption("joda", "Joda-Time"))), fields[0])
    assertEquals(
      QuestionField("question_1", "Targets", options = listOf(QuestionOption("jvm", "JVM"), QuestionOption("js", "JS")), multiple = true, freeText = true, freeTextId = "question_1_custom"),
      fields[1],
    )
  }

  @Test
  fun `Codex's note field is folded into its question`() {
    val schema = ElicitationSchema(
      properties = mapOf(
        "scope" to ElicitationPropertySchema.StringProperty(title = "How far should this go?", description = "Scope", oneOf = listOf(EnumOption("Small", "Small"), EnumOption("None of the above", "None of the above", "Provide a different answer in the note field."))),
        "scope__note" to ElicitationPropertySchema.StringProperty(title = "Additional answer or note", _meta = meta("""{"codex":{"questionId":"scope","role":"user_note","isSecret":false}}""")),
        "name" to ElicitationPropertySchema.StringProperty(title = "What is it called?"),
      ),
      required = listOf("scope", "name"),
    )
    val fields = questionFields(schema)
    assertEquals(listOf("scope", "name"), fields.map { it.id })
    assertEquals(true, fields[0].freeText)
    assertEquals("scope__note", fields[0].freeTextId)
    assertEquals(listOf("Small", "None of the above"), fields[0].options.map { it.value })
    // A question without options is answered in words, under its own id.
    assertEquals(QuestionField("name", "What is it called?", freeText = true, required = true), fields[1])
  }

  @Test
  fun `a property j3 has no control for is a text field`() {
    val schema = ElicitationSchema(properties = mapOf(
      "count" to ElicitationPropertySchema.IntegerProperty(title = "How many?"),
      "sure" to ElicitationPropertySchema.BooleanProperty(description = "Really?"),
      "ratio" to ElicitationPropertySchema.NumberProperty(),
      // Looks like a custom field, but there is no question for it to belong to.
      "orphan_custom" to ElicitationPropertySchema.StringProperty(title = "Other"),
    ), required = listOf("count"))
    assertEquals(
      listOf(
        QuestionField("count", "How many?", freeText = true, required = true),
        QuestionField("sure", "sure", "Really?", freeText = true),
        QuestionField("ratio", "ratio", freeText = true),
        QuestionField("orphan_custom", "Other", freeText = true),
      ),
      questionFields(schema),
    )
  }

  @Test
  fun `a form without properties has no fields`() {
    assertEquals(emptyList<QuestionField>(), questionFields(ElicitationSchema()))
  }

  private val single = QuestionField("q", "Q", options = listOf(QuestionOption("a", "A"), QuestionOption("b", "B")), freeText = true, freeTextId = "q_custom")
  private val several = QuestionField("m", "M", options = listOf(QuestionOption("x", "X"), QuestionOption("y", "Y")), multiple = true)
  private val words = QuestionField("w", "W", freeText = true)

  @Test
  fun `a choice is sent as the option's value`() {
    assertEquals(mapOf("q" to ElicitationContentValue.StringValue("b")), questionAnswer(listOf(single, several), mapOf("q" to listOf("b"))))
  }

  @Test
  fun `several choices are sent as a list`() {
    assertEquals(
      mapOf("m" to ElicitationContentValue.StringArrayValue(listOf("x", "y"))),
      questionAnswer(listOf(single, several), mapOf("m" to listOf("x", "y"))),
    )
  }

  @Test
  fun `free text alone is sent in the field the agent has for it`() {
    assertEquals(mapOf("q_custom" to ElicitationContentValue.StringValue("Joda")), questionAnswer(listOf(single), mapOf("q_custom" to listOf("Joda"))))
    assertEquals(mapOf("w" to ElicitationContentValue.StringValue("hello")), questionAnswer(listOf(words), mapOf("w" to listOf("hello"))))
  }

  @Test
  fun `a choice and free text are both sent`() {
    assertEquals(
      mapOf("q" to ElicitationContentValue.StringValue("a"), "q_custom" to ElicitationContentValue.StringValue("but newer")),
      questionAnswer(listOf(single), mapOf("q" to listOf("a"), "q_custom" to listOf("but newer"))),
    )
  }

  @Test
  fun `nothing is sent for what was not asked or not answered`() {
    assertEquals(
      emptyMap<String, ElicitationContentValue>(),
      questionAnswer(listOf(single, several, words), mapOf("q" to listOf("not-an-option"), "q_custom" to listOf("  "), "stranger" to listOf("x"), "m" to emptyList())),
    )
  }

  @Test
  fun `text for a number or a yes-no property is sent as that type when it reads as one`() {
    val schema = ElicitationSchema(properties = mapOf(
      "count" to ElicitationPropertySchema.IntegerProperty(), "sure" to ElicitationPropertySchema.BooleanProperty(), "ratio" to ElicitationPropertySchema.NumberProperty(),
    ))
    val fields = questionFields(schema)
    assertEquals(
      mapOf("count" to ElicitationContentValue.IntegerValue(3), "sure" to ElicitationContentValue.BooleanValue(true), "ratio" to ElicitationContentValue.NumberValue(0.5)),
      questionAnswer(fields, mapOf("count" to listOf(" 3 "), "sure" to listOf("Yes"), "ratio" to listOf("0.5")), schema),
    )
    // What does not read as the type goes as the user typed it: the agent decides what to make of it.
    assertEquals(mapOf("count" to ElicitationContentValue.StringValue("three")), questionAnswer(fields, mapOf("count" to listOf("three")), schema))
  }

  @Test
  fun `Codex's time limit is read from the request`() {
    assertEquals(42L, autoAnswerSeconds(meta("""{"codex":{"autoResolutionMs":42000}}""")))
    assertEquals(1L, autoAnswerSeconds(meta("""{"codex":{"autoResolutionMs":200}}""")))
    assertEquals(null, autoAnswerSeconds(meta("""{"codex":{"autoResolutionMs":null}}""")))
    assertEquals(null, autoAnswerSeconds(meta("""{"codex":{"autoResolutionMs":"soon"}}""")))
    assertEquals(null, autoAnswerSeconds(null))
  }

  @Test
  fun `what a call names is read from its raw input, the sort of subagent or the skill`() {
    assertEquals("codex:codex-rescue", toolSubject(meta("""{"description":"Review","prompt":"Do it","subagent_type":"codex:codex-rescue"}""")))
    assertEquals("superpowers:brainstorming", toolSubject(meta("""{"skill":"superpowers:brainstorming","args":"x"}""")))
    assertEquals(null, toolSubject(meta("""{"subagent_type":"  "}""")))
    assertEquals(null, toolSubject(meta("""{"subagent_type":7}""")))
    assertEquals(null, toolSubject(meta("""{"command":"ls"}""")))
    assertEquals(null, toolSubject(meta("""["skill"]""")))
    assertEquals(null, toolSubject(null))
    // Only what is shaped like a name is taken: anything else may be anything, and would be kept with the thread.
    assertEquals(null, toolSubject(meta("""{"skill":"a\nb"}""")))
    assertEquals(null, toolSubject(meta("""{"skill":"Bearer secret-token"}""")))
    assertEquals(null, toolSubject(meta("""{"subagent_type":"key=abc"}""")))
    assertEquals(null, toolSubject(meta("""{"skill":"${"x".repeat(500)}"}""")))
    assertEquals("general-purpose", toolSubject(meta("""{"subagent_type":" general-purpose "}""")))
  }

  @Test
  fun `the plan of a plan review is read from the raw input of its tool call`() {
    assertEquals("1. Do it", planText(meta("""{"plan":"1. Do it","allowedPrompts":[]}""")))
    assertEquals(null, planText(meta("""{"plan":"  "}""")))
    assertEquals(null, planText(meta("""{"plan":7}""")))
    assertEquals(null, planText(meta("""["plan"]""")))
    assertEquals(null, planText(null))
  }
}
