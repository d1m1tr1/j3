package j3.agents

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdateOfferTest {
  private fun sign(a: String, b: String): Int? = compareVersions(a, b)?.let { Integer.signum(it) }

  @Test
  fun `versions compare by numbers, part by part`() {
    assertEquals(-1, sign("2.1.341", "2.1.345"))
    assertEquals(1, sign("2.1.345", "2.1.341"))
    assertEquals(0, sign("2.1", "2.1.0"))
    assertEquals(1, sign("2.10", "2.9"))
    assertEquals(0, sign("v2.1.3", "2.1.3"))
  }

  @Test
  fun `a version with letters is lower than the same numbers without`() {
    assertEquals(-1, sign("1.0.0-beta.1", "1.0.0"))
    assertEquals(1, sign("1.0.0", "1.0.0-beta.1"))
    assertEquals(-1, sign("1.0.0-alpha", "1.0.0-beta"))
    assertEquals(-1, sign("1.0.0-beta.2", "1.0.0-beta.10"))
    assertEquals(1, sign("1.0.1-beta.1", "1.0.0"))
  }

  @Test
  fun `a word that is no version compares to nothing`() {
    assertNull(compareVersions("abc", "1.0"))
    assertNull(compareVersions("1.0", ""))
    assertNull(compareVersions("1." + "1".repeat(64), "1.0"))
    assertNull(compareVersions("1.0 beta", "1.0"))
  }

  private fun offer(installed: String? = "2.1.341", newest: String? = "2.1.345", channel: Channel? = Channel.LATEST, minimum: String? = null, turnedOff: Boolean = false, why: NotKnownWhy? = null) =
    updateOffer(installed, newest, channel, minimum, turnedOff, why)

  @Test
  fun `a higher version is an update`() {
    assertEquals(Offer.Newer("2.1.345"), offer())
    assertEquals(Offer.Newer("2.1.345"), offer(channel = Channel.STABLE))
    assertEquals(Offer.Newer("0.177.1"), offer(installed = "0.170.0", newest = "0.177.1", channel = null))
  }

  @Test
  fun `the same version on latest or with no channel is the newest`() {
    assertEquals(Offer.Newest, offer(newest = "2.1.341"))
    assertEquals(Offer.Newest, offer(newest = "2.1.341", channel = null))
  }

  @Test
  fun `on stable the row names the channel's version, never newest`() {
    assertEquals(Offer.Channel("2.1.341", older = false), offer(newest = "2.1.341", channel = Channel.STABLE))
    assertEquals(Offer.Channel("2.1.341", older = true), offer(installed = "2.1.345", newest = "2.1.341", channel = Channel.STABLE))
  }

  @Test
  fun `a lower version of the place is named, never newest, and is no update`() {
    assertEquals(Offer.Channel("2.1.332", older = true), offer(installed = "2.1.345", newest = "2.1.332", channel = null))
    assertEquals(Offer.Channel("2.1.332", older = true), offer(installed = "2.1.345", newest = "2.1.332", channel = Channel.LATEST))
  }

  @Test
  fun `a beta is never offered over a release`() {
    assertEquals(Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER), offer(newest = "2.1.346-beta.1"))
    assertEquals(Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER), offer(newest = "2.1.346-beta.1", channel = null))
    assertTrue(offer(newest = "2.1.346-beta.1", channel = Channel.STABLE) !is Offer.Newer)
    assertEquals(Offer.Newer("2.1.346-beta.2"), offer(installed = "2.1.346-beta.1", newest = "2.1.346-beta.2"))
  }

  @Test
  fun `a version below the minimum is never offered, and wins over an update`() {
    assertEquals(Offer.BelowMinimum("2.1.330", "2.1.340"), offer(newest = "2.1.330", channel = Channel.STABLE, minimum = "2.1.340"))
    assertEquals(Offer.BelowMinimum("2.1.345", "2.1.350"), offer(newest = "2.1.345", minimum = "2.1.350"))
    assertEquals(Offer.Newer("2.1.345"), offer(newest = "2.1.345", minimum = "2.1.340"))
  }

  @Test
  fun `updates turned off win over everything`() {
    assertEquals(Offer.TurnedOff, offer(turnedOff = true))
    assertEquals(Offer.TurnedOff, offer(installed = null, newest = null, turnedOff = true, why = NotKnownWhy.NO_ANSWER))
  }

  @Test
  fun `what j3 cannot know is not known`() {
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_VERSION), offer(installed = null))
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_VERSION), offer(installed = "weird"))
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_ANSWER), offer(newest = null))
    assertEquals(Offer.NotKnown(NotKnownWhy.STRANGE_ANSWER), offer(newest = "<html>"))
    assertEquals(Offer.NotKnown(NotKnownWhy.SWITCH_OFF), offer(why = NotKnownWhy.SWITCH_OFF))
    assertEquals(Offer.NotKnown(NotKnownWhy.NO_PLACE), offer(newest = null, why = NotKnownWhy.NO_PLACE))
    assertEquals(Offer.NotKnown(NotKnownWhy.SETTINGS), offer(channel = null, why = NotKnownWhy.SETTINGS))
  }
}
