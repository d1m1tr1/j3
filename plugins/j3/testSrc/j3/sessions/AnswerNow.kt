package j3.sessions

/** Answers the request as it stands now: for a test that is not about a request that changes under its answer. */
internal suspend fun ThreadSession.answer(permissionKey: String, choiceId: String?) = answer(permissionKey, choiceId, revisionOf(permissionKey))
