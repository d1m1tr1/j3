package j3.sessions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Answers the request [permissionKey] of the thread of [session] with the choice [choiceId], in [scope]. A click
 * answers a request this way and no other: the row of the request in the thread and the card of the Details window
 * both call this, so an answer given in one place is the answer in the other. [seenRevision] is the revision of the
 * request as it was drawn where the click was made: a request that changed since takes no answer
 * ([ThreadSession.answer]). A request that was answered already takes no second answer.
 */
fun answerRequest(scope: CoroutineScope, session: ThreadSession, permissionKey: String, choiceId: String?, seenRevision: Int): Job =
  scope.launch { session.answer(permissionKey, choiceId, seenRevision) }

/**
 * [answerRequest] for a caller on the UI thread that has no session at hand: [sessionOf] finds the session in the
 * launched work, off the caller's thread. A thread that is gone gets no answer.
 */
fun answerRequest(scope: CoroutineScope, sessionOf: () -> ThreadSession?, permissionKey: String, choiceId: String?, seenRevision: Int): Job =
  scope.launch(Dispatchers.Default) { sessionOf()?.answer(permissionKey, choiceId, seenRevision) }
