package j3.update

import j3.agents.Fetched

/*
 * One look for the newest release of j3 (issue #18, plan "Calls made" 1 and 2): one plain GET of one address, read
 * by [releaseOf]. Nothing of the answer is logged.
 */

/** What a look found. */
sealed interface Look {
  /** A higher version, its file for this computer (null: none, or no `.sha256` of it), at the time [at]. */
  data class Newer(val release: Release, val asset: Pair<Asset, Asset>?, val at: Long, val withoutSum: Boolean = false) : Look
  data class UpToDate(val own: String, val at: Long) : Look
  /** GitHub asked j3 to wait [minutes]. */
  data class Wait(val minutes: Int) : Look
  /** No answer that j3 could read from [host]. */
  data class Failed(val host: String) : Look
  /** The newest tag is no version. */
  data object NotAVersion : Look
  /** j3 does not know its own version: nothing is asked. */
  data object OwnUnknown : Look
}

/** The host the window names for a failure: the one the user knows. */
const val GITHUB_HOST: String = "github.com"

/** One look (Calls made 1, 2). [fetch] is `NewestFetch(timeoutMs = 10_000, maxBytes = 1 shl 20)` in the app. */
suspend fun lookForRelease(address: String, own: String?, os: Os, arch: String, fetch: suspend (String) -> Fetched, now: () -> Long): Look {
  if (own == null) return Look.OwnUnknown
  return when (val answer = fetch(address)) {
    is Fetched.Failed -> Look.Failed(GITHUB_HOST)
    is Fetched.Refused -> waitMinutes(answer, now())?.let { Look.Wait(it) } ?: Look.Failed(GITHUB_HOST)
    is Fetched.Body -> {
      val release = releaseOf(answer.text)
      when {
        release != null && isNewer(release, own) -> Look.Newer(release, assetFor(release, os, arch), now(), fileWithoutSum(release, os, arch))
        release != null -> Look.UpToDate(own, now())
        tagOf(answer.text) != null -> Look.NotAVersion
        else -> Look.Failed(GITHUB_HOST)
      }
    }
  }
}

/**
 * The minutes that GitHub asks j3 to wait: a 403 or 429 with `x-ratelimit-remaining: 0` and a time in
 * `x-ratelimit-reset` (seconds since 1970). At least 1, at most a week. Null for any other refusal.
 */
fun waitMinutes(refused: Fetched.Refused, now: Long): Int? {
  if (refused.code != 403 && refused.code != 429) return null
  if (refused.remaining?.trim() != "0") return null
  val reset = refused.reset?.trim()?.toLongOrNull()?.takeIf { it in 0..MAX_RESET_S } ?: return null
  val minutes = ((reset * 1000 - now + 59_999) / 60_000).coerceAtLeast(1)
  // A wait of more than a week is no limit of GitHub's: j3 cannot say how long, so it is a failure.
  return minutes.takeIf { it <= 7 * 24 * 60 }?.toInt()
}

/** The latest time of a reset that j3 reads, in seconds since 1970 (the year 2286): nothing overflows below it. */
private const val MAX_RESET_S: Long = 9_999_999_999L

/** The `Accept` of the look, as GitHub asks for its API. */
const val GITHUB_JSON: String = "application/vnd.github+json"
