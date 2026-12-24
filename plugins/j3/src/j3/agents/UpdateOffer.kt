package j3.agents

import j3.git.lineOf

/*
 * What the row of an agent offers, from its installed version and the newest version of its place (spec
 * 2026-12-11, "The comparison"). Only a higher version for this install is an update; no answer is better than a
 * wrong one.
 */

private const val VERSION_WORD_MAX = 64

/** A version split in its numbers and the part after `-` (null: none). */
private class Parts(val numbers: List<Long>, val letters: String?)

private fun partsOf(version: String): Parts? {
  val word = version.trim().removePrefix("v")
  if (word.isEmpty() || word.length > VERSION_WORD_MAX || !VERSION.matches(word)) return null
  val numbers = word.substringBefore('-').split('.').map { it.toLongOrNull() ?: return null }
  return Parts(numbers, word.substringAfter('-', "").ifEmpty { null })
}

/** Whether [version] is a version with a part after `-`: `1.0.0-beta.1`. */
fun hasLetters(version: String): Boolean = partsOf(version)?.letters != null

/**
 * Below 0, 0 or above 0 as [a] is lower than, the same as or higher than [b]: by numbers part by part, a missing part
 * counting as 0. A version with letters is lower than the same numbers without. Two with letters compare by their
 * word, then by the number after it. Null when either is no version.
 */
fun compareVersions(a: String, b: String): Int? {
  val x = partsOf(a) ?: return null
  val y = partsOf(b) ?: return null
  for (k in 0 until maxOf(x.numbers.size, y.numbers.size)) {
    val c = x.numbers.getOrElse(k) { 0 }.compareTo(y.numbers.getOrElse(k) { 0 })
    if (c != 0) return c
  }
  val p = x.letters
  val q = y.letters
  return when {
    p == null && q == null -> 0
    p == null -> 1
    q == null -> -1
    else -> {
      val word = p.substringBefore('.').compareTo(q.substringBefore('.'))
      if (word != 0) word else (p.substringAfter('.', "").toLongOrNull() ?: 0).compareTo(q.substringAfter('.', "").toLongOrNull() ?: 0)
    }
  }
}

/** What the row offers. */
sealed interface Offer {
  /** A higher [version] is known for this install: `Update`. */
  data class Newer(val version: String) : Offer

  /** The installed version is the newest: on the `latest` channel, or of a place with no channels. */
  data object Newest : Offer

  /** The place names [version], the same as the installed one or lower ([older]): no button, never `newest`. */
  data class Channel(val version: String, val older: Boolean) : Offer

  /** The place names [version], below Claude's [minimum]: no button. */
  data class BelowMinimum(val version: String, val minimum: String) : Offer

  /** Claude Code's updates are turned off: no button, no link. */
  data object TurnedOff : Offer

  /** Whether there is a newer version is not known: the link `Check for updates`. */
  data class NotKnown(val why: NotKnownWhy) : Offer
}

/**
 * Why the newest version is not known: the switch is off, no public place is known for this install, the place did
 * not answer, its answer was strange, the installed version is not known, or a settings file could not be read.
 */
enum class NotKnownWhy { SWITCH_OFF, NO_PLACE, NO_ANSWER, STRANGE_ANSWER, NO_VERSION, SETTINGS }

/**
 * The offer for the [installed] version and the [newest] version of its place on [channel] (null: a place with no
 * channels). [turnedOff] wins over all, then a known reason ([why]) that the newest is not known. A newest version
 * with letters over an installed one without is a strange answer. A newest version below [minimum] is never offered.
 */
fun updateOffer(installed: String?, newest: String?, channel: Channel?, minimum: String?, turnedOff: Boolean, why: NotKnownWhy?): Offer {
  if (turnedOff) return Offer.TurnedOff
  if (why != null) return Offer.NotKnown(why)
  if (installed == null || partsOf(installed) == null) return Offer.NotKnown(NotKnownWhy.NO_VERSION)
  if (newest == null) return Offer.NotKnown(NotKnownWhy.NO_ANSWER)
  val order = compareVersions(installed, newest) ?: return Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER)
  if (hasLetters(newest) && !hasLetters(installed)) return Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER)
  val word = newest.trim().removePrefix("v")
  if (minimum != null && compareVersions(word, minimum)?.let { it < 0 } == true) return Offer.BelowMinimum(word, minimum)
  return when {
    order < 0 -> Offer.Newer(word)
    channel == Channel.STABLE -> Offer.Channel(word, older = order > 0)
    order == 0 -> Offer.Newest
    else -> Offer.Channel(word, older = true)
  }
}

/**
 * What the offer adds to a row: the [words] after the row's own (null: none), the part of them drawn bold
 * ([strong]), the tooltip over them ([tip]) and the [extraLine] under the row.
 */
data class OfferWords(val words: String?, val strong: String?, val tip: String?, val extraLine: String?)

/** The words that name the version [version] of [place]: `stable channel: 2.1.341`, or `registry.npmjs.org: 2.1.341`. */
private fun placeVersion(place: Place?, version: String): String = when (val channel = place?.channel) {
  null -> (place?.said?.let { "$it: " } ?: "") + version
  else -> "${channel.word} channel: $version"
}

/**
 * The words of [offer] on the row of the agent [name], with the [place] that named the version and Claude's settings
 * ([claude]). [off] is where updates were found turned off. [home] is written `~` in a file's path. The tooltip of updates turned off names the variable and where
 * j3 found it, never its value.
 */
fun offerWords(offer: Offer, name: String, place: Place?, claude: ClaudeUpdates?, home: String, off: Found? = claude?.updatesOff): OfferWords {
  val who = lineOf(name.take(400), 80)
  val background = "$who does not update itself in the background.".takeIf { claude?.autoUpdaterOff != null && offer !is Offer.TurnedOff }
  return when (offer) {
    is Offer.Newer -> {
      val words = if (place?.channel == Channel.STABLE) placeVersion(place, offer.version) else "${offer.version} is available"
      OfferWords(words, words, null, background)
    }
    Offer.Newest -> OfferWords("newest", null, null, background)
    is Offer.Channel -> OfferWords(
      placeVersion(place, offer.version), null,
      "$who's own updates move to the channel's version, also when it is older.".takeIf { offer.older && place?.channel == Channel.STABLE }, background,
    )
    is Offer.BelowMinimum -> OfferWords("${placeVersion(place, offer.version)}, below the minimum ${offer.minimum} in Claude's settings", null, null, background)
    Offer.TurnedOff -> {
      val where = when (val found = off) {
        is Found.File -> "j3 found it in the env of ${j3.settings.shortPath(found.path, home)}."
        else -> "j3 found it in the environment it starts $who with."
      }
      OfferWords("updates are turned off for $who", null, "$DISABLE_UPDATES turns off all updates of $who, also claude update. $where", null)
    }
    is Offer.NotKnown -> OfferWords(null, null, null, background)
  }
}

/** The tooltip of `Check for updates`: j3 cannot tell, and the command it runs, [program] as the row names it. */
fun checkForUpdatesTip(name: String, program: String): String =
  "j3 cannot tell whether there is a newer ${lineOf(name.take(400), 80)}. This runs its own update command: ${lineOf(program.take(2_000), 300)} update"
