package j3.sessions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Answers the request [permissionKey] of the thread of [session] with the choice [choiceId], in [scope]. A click
 * answers a request this way and no other: the row of the request in the thread and the card of the Details window
 * both call this, so an answer given in one place is the answer in the other. A request that was answered already
 * takes no second answer ([ThreadSession.answer]).
 */
fun answerRequest(scope: CoroutineScope, session: ThreadSession, permissionKey: String, choiceId: String?): Job =
  scope.launch { session.answer(permissionKey, choiceId) }
