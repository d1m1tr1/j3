package j3.agents.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.ElicitationContentValue
import com.agentclientprotocol.model.ElicitationPropertySchema
import com.agentclientprotocol.model.ElicitationSchema
import com.agentclientprotocol.model.MultiSelectItems
import j3.agents.QuestionField
import j3.agents.QuestionOption
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

// The only place that knows the shapes of the forms the agents send as questions.

private const val CUSTOM_SUFFIX = "_custom"

@OptIn(UnstableApi::class)
private fun title(property: ElicitationPropertySchema): String? = when (property) {
  is ElicitationPropertySchema.StringProperty -> property.title
  is ElicitationPropertySchema.ArrayProperty -> property.title
  is ElicitationPropertySchema.BooleanProperty -> property.title
  is ElicitationPropertySchema.IntegerProperty -> property.title
  is ElicitationPropertySchema.NumberProperty -> property.title
}

@OptIn(UnstableApi::class)
private fun description(property: ElicitationPropertySchema): String? = when (property) {
  is ElicitationPropertySchema.StringProperty -> property.description
  is ElicitationPropertySchema.ArrayProperty -> property.description
  is ElicitationPropertySchema.BooleanProperty -> property.description
  is ElicitationPropertySchema.IntegerProperty -> property.description
  is ElicitationPropertySchema.NumberProperty -> property.description
}

/** The answers a property offers. Empty for a property that is answered in words. */
@OptIn(UnstableApi::class)
private fun options(property: ElicitationPropertySchema): List<QuestionOption> = when (property) {
  is ElicitationPropertySchema.StringProperty ->
    property.oneOf?.map { QuestionOption(it.value, it.title, it.description) } ?: property.enumValues.orEmpty().map { QuestionOption(it, it) }
  is ElicitationPropertySchema.ArrayProperty -> when (val items = property.items) {
    is MultiSelectItems.Titled -> items.items.options.map { QuestionOption(it.value, it.title, it.description) }
    is MultiSelectItems.Untitled -> items.items.values.map { QuestionOption(it, it) }
  }
  else -> emptyList()
}

/** True for a string property without options: the only kind that can hold the user's own words for another question. */
@OptIn(UnstableApi::class)
private fun isPlainText(property: ElicitationPropertySchema) = property is ElicitationPropertySchema.StringProperty && options(property).isEmpty()

/**
 * The question a property holds the user's own words for, or null when it is a question itself.
 * Codex marks its note field in `_meta`. Claude names its field `<question>_custom`.
 */
@OptIn(UnstableApi::class)
private fun noteOf(id: String, property: ElicitationPropertySchema, properties: Map<String, ElicitationPropertySchema>): String? {
  if (!isPlainText(property)) return null
  val codex = (property._meta as? JsonObject)?.get("codex") as? JsonObject
  val marked = ((codex?.get("questionId") as? JsonPrimitive)?.takeIf { it.isString }?.content)
    ?.takeIf { (codex?.get("role") as? JsonPrimitive)?.content == "user_note" }
  val named = id.removeSuffix(CUSTOM_SUFFIX).takeIf { id.endsWith(CUSTOM_SUFFIX) }
  val question = marked ?: named ?: return null
  // Only a question with options takes a note. Any other property stays a field of its own, so nothing is hidden.
  return question.takeIf { it != id && properties[it]?.let { owner -> options(owner).isNotEmpty() } == true }
}

/**
 * A form as the questions j3 shows. A field for the user's own words is folded into the question it belongs to.
 * A property j3 has no control for (a number, a yes-no value, text) is a question answered in words.
 */
@OptIn(UnstableApi::class)
fun questionFields(schema: ElicitationSchema): List<QuestionField> {
  val properties = schema.properties
  val notes = HashMap<String, String>()
  for ((id, property) in properties) {
    val question = noteOf(id, property, properties) ?: continue
    // The first note of a question is folded into it. A second one stays a field of its own.
    if (question !in notes) notes[question] = id
  }
  val folded = notes.values.toSet()
  val required = schema.required.orEmpty().toSet()
  return properties.filterKeys { it !in folded }.map { (id, property) ->
    val options = options(property)
    QuestionField(
      id = id, title = title(property) ?: id, description = description(property), options = options,
      multiple = property is ElicitationPropertySchema.ArrayProperty,
      freeText = options.isEmpty() || id in notes, required = id in required, freeTextId = notes[id],
    )
  }
}

/** [text] as the value of [property]'s type when it reads as one, else as the text it is. */
@OptIn(UnstableApi::class)
private fun typed(text: String, property: ElicitationPropertySchema?): ElicitationContentValue = when (property) {
  is ElicitationPropertySchema.IntegerProperty -> text.toLongOrNull()?.let { ElicitationContentValue.IntegerValue(it) }
  is ElicitationPropertySchema.NumberProperty -> text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { ElicitationContentValue.NumberValue(it) }
  is ElicitationPropertySchema.BooleanProperty -> when (text.lowercase()) {
    "true", "yes", "y" -> ElicitationContentValue.BooleanValue(true)
    "false", "no", "n" -> ElicitationContentValue.BooleanValue(false)
    else -> null
  }
  else -> null
} ?: ElicitationContentValue.StringValue(text)

/**
 * The user's [answers] as the content of the agent's form. [answers] holds picked option values by field id and the
 * user's own words by [QuestionField.freeTextId], or by the field id for a field without options. Only what [fields]
 * asked for is sent, and only options the agent offered. [schema] says which type a property answered in words has.
 */
@OptIn(UnstableApi::class)
fun questionAnswer(fields: List<QuestionField>, answers: Map<String, List<String>>, schema: ElicitationSchema? = null): Map<String, ElicitationContentValue> {
  val content = LinkedHashMap<String, ElicitationContentValue>()
  for (field in fields) {
    val given = answers[field.id].orEmpty()
    if (field.options.isEmpty()) {
      given.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { content[field.id] = typed(it, schema?.properties?.get(field.id)) }
      continue
    }
    val offered = field.options.map { it.value }.toSet()
    val picked = given.filter { it in offered }.distinct()
    if (picked.isNotEmpty()) {
      content[field.id] = if (field.multiple) ElicitationContentValue.StringArrayValue(picked) else ElicitationContentValue.StringValue(picked.first())
    }
    val noteId = field.freeTextId ?: continue
    answers[noteId]?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { content[noteId] = ElicitationContentValue.StringValue(it) }
  }
  return content
}

/** After how many seconds the agent answers its own question, from the request's `_meta`. Codex says so; null when nobody does. */
internal fun autoAnswerSeconds(meta: JsonElement?): Long? {
  val codex = (meta as? JsonObject)?.get("codex") as? JsonObject
  val ms = (codex?.get("autoResolutionMs") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return null
  return ((ms + 999) / 1000).coerceAtLeast(0)
}
