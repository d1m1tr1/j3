package j3.settings

import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions

/**
 * The sign-ins of the agents. [find] is an agent as the settings have it now, null for one that is gone; [offered]
 * says whether j3 can open the sign-in of an agent, and [open] opens it under the agent's name. On the UI thread.
 */
class SignIns(
  val find: (agentId: String) -> AgentDefinition? = AgentDefinitions::byId,
  val offered: (agentId: String) -> Boolean = SignInTerminal::offered,
  val open: (agentId: String, agentName: String) -> Unit = { id, name -> SignInTerminal.open(null, null, id, name) },
)
