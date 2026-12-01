package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import j3.agents.AgentDefinitions
import j3.ui.ThreadStatus
import j3.ui.statusColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent
import javax.swing.JTextArea
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

@Composable
private fun dotColor(dot: AgentDot): Color = when (dot) {
  AgentDot.READY -> statusColor(ThreadStatus.WORKING)
  AgentDot.ATTENTION -> statusColor(ThreadStatus.APPROVAL)
  AgentDot.OFF -> JewelTheme.globalColors.text.info
}

/** A heading above a group of rows, as the settings pages and the welcome page write them. */
@Composable
internal fun SectionHeading(text: String) {
  Text(text.uppercase(), color = JewelTheme.globalColors.text.info, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
}

/** One agent: a dot for its state, its name, what is known of it, and what can be done about it. */
@Composable
internal fun AgentRow(row: AgentRowView, stacked: Boolean = false, buttons: @Composable () -> Unit) {
  val colors = JewelTheme.globalColors
  if (stacked) {
    // For a narrow column: the name and the buttons on one line, and what is known of the agent under them at full width.
    Column(
      Modifier.fillMaxWidth().border(1.dp, colors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(dotColor(row.dot), CircleShape).semantics { contentDescription = row.dot.meaning })
        Text(row.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        buttons()
      }
      Text(row.line, color = colors.text.info)
      row.note?.let { Text(it, color = colors.text.info) }
    }
    return
  }
  Row(
    Modifier.fillMaxWidth().border(1.dp, colors.borders.normal, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.size(8.dp).background(dotColor(row.dot), CircleShape).semantics { contentDescription = row.dot.meaning })
    Text(row.name, fontWeight = FontWeight.Medium, modifier = Modifier.width(96.dp))
    Column(Modifier.weight(1f)) {
      Text(row.line, color = colors.text.info)
      row.note?.let { Text(it, color = colors.text.info) }
    }
    buttons()
  }
}

/** A warning that stays until it is closed. */
@Composable
private fun WarningRow(text: String, onDismiss: () -> Unit) {
  val amber = statusColor(ThreadStatus.APPROVAL)
  Row(
    Modifier.fillMaxWidth().background(amber.copy(alpha = 0.07f), RoundedCornerShape(8.dp)).border(1.dp, amber.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
      .padding(horizontal = 10.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, modifier = Modifier.weight(1f))
    OutlinedButton(onClick = onDismiss) { Text("Dismiss") }
  }
}

/** What the Agents page can do. */
internal class AgentsPageActions(
  val check: (agentId: String?) -> Unit, val add: () -> Unit, val edit: (CustomAgent) -> Unit, val remove: (CustomAgent) -> Unit,
  val dismiss: () -> Unit,
)

@Composable
internal fun AgentsPageContent(
  rows: List<AgentRowView>, custom: List<CustomAgent>, dropped: Int, actions: AgentsPageActions,
  /** The custom agents can be changed: false until the settings were read, when a change would not be kept. */
  editable: Boolean = true,
) {
  val colors = JewelTheme.globalColors
  // The section's title stands above and gives the page its edge: nothing is added at the left or the top.
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      // The section's own title stands above: no second heading here.
      Box(Modifier.weight(1f))
      OutlinedButton(onClick = { actions.check(null) }) { Text("Refresh") }
    }
    for (row in rows) AgentRow(row) { OutlinedButton(onClick = { actions.check(row.id) }) { Text("Check again") } }
    Text("j3 uses the sign-in of each agent's own program. It asks for no key and stores none. Checking an agent sends it no prompt.", color = colors.text.info)
    SectionHeading("Custom agents")
    if (dropped > 0) WarningRow(droppedAgentWarning(dropped)) { actions.dismiss() }
    for (agent in custom) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(agent.name, fontWeight = FontWeight.Medium, modifier = Modifier.width(110.dp))
        Box(Modifier.weight(1f)) {
          Text(
            commandLineText(agent.command), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
            modifier = Modifier.background(colors.borders.normal.copy(alpha = 0.35f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
        OutlinedButton(onClick = { actions.edit(agent) }, enabled = editable) { Text("Edit") }
        OutlinedButton(onClick = { actions.remove(agent) }, enabled = editable) { Text("Remove") }
      }
    }
    if (custom.isEmpty()) Text("Any program that speaks the Agent Client Protocol on its standard input and output.", color = colors.text.info)
    Row { OutlinedButton(onClick = actions.add, enabled = editable) { Text("Add agent…") } }
    Text("An agent is started only when a thread uses it. A thread whose agent was removed stays readable.", color = colors.text.info)
  }
}

/** The form for a custom agent: a name and a command line. It shows the words that will run, and runs nothing. */
internal class CustomAgentDialog(parent: JComponent?, private val taken: Set<String>, private val editing: CustomAgent?) :
  DialogWrapper(null, parent, true, IdeModalityType.IDE) {
  private val name = JBTextField(editing?.name.orEmpty(), 32)
  private val command = JBTextField(editing?.let { commandLineText(it.command) }.orEmpty(), 32)
  private val words = JTextArea(4, 32).apply {
    isEditable = false
    isOpaque = false
    font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, font.size))
  }

  /** The agent of the form, once it was accepted. */
  var agent: CustomAgent? = null
    private set

  init {
    title = if (editing == null) "Add Agent" else "Edit Agent"
    command.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(e: DocumentEvent) = showWords()
      override fun removeUpdate(e: DocumentEvent) = showWords()
      override fun changedUpdate(e: DocumentEvent) = showWords()
    })
    showWords()
    init()
  }

  private fun showWords() {
    words.text = argumentLines(command.text)?.joinToString("\n")?.ifEmpty { "Nothing yet." } ?: UNCLOSED_QUOTE
  }

  internal fun form(): DialogPanel = panel {
    row("Name:") { cell(name).align(AlignX.FILL) }
    row("Command:") { cell(command).align(AlignX.FILL).comment(COMMAND_NOTE, 60) }
    row("Runs as:") { cell(words).align(AlignX.FILL).comment("Each line is one word handed to the system. No shell reads the command.", 60) }
  }

  override fun createCenterPanel(): JComponent = form()

  override fun getPreferredFocusedComponent(): JComponent = name

  private fun entry(): AgentEntry = customAgentEntry(name.text, command.text, taken, editing?.id)

  override fun doValidate(): ValidationInfo? {
    // Nothing is said about a form that is still empty.
    if (name.text.isBlank() && command.text.isBlank()) return null
    return (entry() as? AgentEntry.Problem)?.let { ValidationInfo(it.text, if (name.text.isBlank()) name else command) }
  }

  override fun doOKAction() {
    when (val entry = entry()) {
      is AgentEntry.Ok -> {
        agent = entry.agent
        super.doOKAction()
      }
      is AgentEntry.Problem -> setErrorText(entry.text, if (name.text.isBlank()) name else command)
    }
  }
}

/**
 * The page "Agents": every agent with its state, and the agents the user added. [dropped] gives the number of the
 * agents that were taken out of the settings for a key in their command; one warning says so, and the user can close it.
 */
internal class J3AgentsConfigurable(
  private val dropped: () -> Int = { 0 },
  /** Told that the user closed the warning. */
  private val dismissed: () -> Unit = {},
) : SearchableConfigurable, com.intellij.openapi.options.Configurable.NoScroll {
  private val service = J3SettingsService.getInstance()
  private val states = AgentStatesService.getInstance().states
  private val model = PageModel({ service.values.value.customAgents }, { service.isLoaded }) { agents -> service.change { it.copy(customAgents = agents) } }
  private val edited = mutableStateOf(model.edited)
  private val warnings = mutableStateOf(0)
  private val loaded = mutableStateOf(service.isLoaded)
  private var open = false
  private var component: JComponent? = null

  override fun getId(): String = SettingsPage.AGENTS.id

  override fun getDisplayName(): String = SettingsPage.AGENTS.title

  private fun set(agents: List<CustomAgent>) {
    model.edited = agents
    edited.value = model.edited
  }

  private fun form(agent: CustomAgent?) {
    val taken = (AgentDefinitions.all().map { it.id } + model.edited.map { it.id }).toSet()
    val dialog = CustomAgentDialog(component, taken, agent)
    if (dialog.showAndGet()) dialog.agent?.let { set(editedAgents(model.edited, it)) }
  }

  override fun createComponent(): JComponent {
    if (!open) {
      open = true
      warnings.value = dropped()
      loaded.value = service.isLoaded
      // The file may be read after the page opened. Until then the custom agents cannot be changed.
      service.whenLoaded {
        loaded.value = true
        if (open && model.follow()) edited.value = model.edited
        if (open) warnings.value = dropped()
      }
      // Asked when the page opens, and when the user asks. Never on a timer.
      states.refresh()
    }
    val actions = AgentsPageActions(
      check = { states.refresh(it) }, add = { form(null) }, edit = { form(it) },
      remove = { agent -> set(model.edited.filterNot { it.id == agent.id }) },
      dismiss = {
        warnings.value = 0
        dismissed()
      },
    )
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return j3.ui.j3ComposePanel {
      val checks by states.checks.collectAsState()
      // The agents as they are set up now: an agent of the form shows here once the page was applied.
      val revision by AgentDefinitions.revision.collectAsState()
      val rows = revision.let { AgentDefinitions.all().map { agentRow(it.id, it.name, checks[it.id]) } }
      AgentsPageContent(rows, edited.value, warnings.value, actions, editable = loaded.value)
    }.also {
      // The page scrolls by itself: the window gives it the room it has.
      it.preferredSize = java.awt.Dimension(560, 420)
      component = it
    }
  }

  override fun isModified(): Boolean = model.isModified

  override fun apply() {
    model.apply()
    // The agents of the settings are the agents now: each is looked for.
    states.refresh()
  }

  override fun reset() {
    model.reset()
    edited.value = model.edited
  }

  override fun disposeUIResources() {
    open = false
    component = null
  }
}
