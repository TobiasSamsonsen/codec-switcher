package app.codecswitcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdviceTest {
    private val rate48 = 2

    private fun clean(seconds: Int) = List(seconds / 2) { sample(2_000, 990, 0) }
    private fun sample(ms: Long, sent: Int?, dropouts: Long) =
        LinkSample(0, ms, ms, true, sent, 990, 0, dropouts * 27, dropouts)

    /** Recorded walking to the far side of a house and back: interval, sent kbps, dropouts. */
    private val walk = clean(54) + listOf(
        sample(2_100, 918, 1), sample(2_000, 848, 2), sample(4_900, 832, 5), sample(4_900, 872, 4),
        sample(5_100, 909, 3), sample(5_000, 937, 2), sample(4_800, 891, 3), sample(4_900, 675, 11),
        sample(5_000, 806, 7), sample(4_900, 922, 2), sample(4_800, 834, 5), sample(5_000, 946, 2),
    ) + clean(20)

    @Test fun `real walk puts 660 on the edge with 330 as the stable option`() {
        val advice = adviseFrom(walk, rate48)!!
        assertEquals(listOf(Verdict.DROPS, Verdict.EDGE, Verdict.STABLE), advice.levels.map { it.verdict })
        assertEquals(LdacQuality.STANDARD, advice.quality)
        assertEquals(LdacQuality.MOBILE, advice.stable)
        assertEquals(47, advice.dropouts)
    }

    @Test fun `no drops means the highest bitrate with no choice to make`() {
        val advice = adviseFrom(clean(120), rate48)!!
        assertEquals(LdacQuality.HIGH, advice.quality)
        assertNull(advice.stable)
    }

    @Test fun `a rare dropout puts the highest bitrate on the edge`() {
        val advice = adviseFrom(clean(118) + sample(2_000, 918, 1), rate48)!!
        assertEquals(LdacQuality.HIGH, advice.quality)
        assertEquals(LdacQuality.STANDARD, advice.stable)
    }

    @Test fun `mild congestion gives a clear middle choice`() {
        val advice = adviseFrom(clean(60) + List(10) { sample(2_000, 900, 2) }, rate48)!!
        assertEquals(LdacQuality.STANDARD, advice.quality)
        assertNull(advice.stable)
    }

    @Test fun `very weak link falls back to the lowest and says so`() {
        val advice = adviseFrom(List(30) { sample(2_000, 200, 6) }, rate48)!!
        assertEquals(LdacQuality.MOBILE, advice.quality)
        assertNull(advice.stable)
        assertTrue(advice.linkTooWeak)
        assertFalse(adviseFrom(walk, rate48)!!.linkTooWeak)
    }

    @Test fun `dropouts count even when the bitrate of that interval is unknown`() {
        val advice = adviseFrom(clean(60) + List(4) { sample(2_000, null, 1) }, rate48)!!
        assertEquals(4, advice.dropouts)
        assertEquals(Verdict.DROPS, advice.levels.first().verdict)
        assertEquals(LdacQuality.STANDARD, advice.quality)
    }

    @Test fun `nothing measured gives no advice`() {
        assertNull(adviseFrom(emptyList(), rate48))
        assertNull(adviseFrom(listOf(sample(2_000, null, 0)), rate48))
    }
}
