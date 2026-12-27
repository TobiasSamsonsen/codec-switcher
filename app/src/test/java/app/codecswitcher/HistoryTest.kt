package app.codecswitcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryTest {
    private val high = HistoryKey("A", Codec.LDAC, 990)
    private val mid = HistoryKey("A", Codec.LDAC, 660)
    private val hour = 3_600_000L

    @Test fun `periods add up per day and bitrate`() {
        val entries = emptyList<HistoryEntry>()
            .plusPeriod(HistoryEntry(100, high, 60_000, 2, 54))
            .plusPeriod(HistoryEntry(100, high, 60_000, 1, 27))
            .plusPeriod(HistoryEntry(100, mid, 60_000, 0, 0))
            .plusPeriod(HistoryEntry(101, high, 60_000, 0, 0))
        assertEquals(3, entries.size)
        assertEquals(HistoryEntry(100, high, 120_000, 3, 81), entries.first { it.day == 100L && it.key == high })
    }

    @Test fun `days past the limit are forgotten`() {
        val entries = listOf(HistoryEntry(10, high, 1, 0, 0), HistoryEntry(11, high, 1, 0, 0))
            .plusPeriod(HistoryEntry(100, high, 1, 0, 0))
        assertEquals(listOf(11L, 100L), entries.map { it.day })
    }

    @Test fun `summary covers one device and period, highest bitrate first`() {
        val summary = listOf(
            HistoryEntry(99, high, hour, 50, 0),
            HistoryEntry(100, mid, hour, 0, 0),
            HistoryEntry(100, high, hour, 6, 0),
            HistoryEntry(101, high, hour, 8, 0),
            HistoryEntry(101, high.copy(address = "B"), hour, 99, 0),
        ).summarize("A", fromDay = 100)
        assertEquals(listOf(high, mid), summary.map { it.key })
        assertEquals(HistorySummary(high, 2 * hour, 14), summary.first())
        assertEquals(7.0, summary.first().perHour!!, 0.001)
    }

    @Test fun `no hourly rate from a few minutes`() {
        assertNull(HistorySummary(high, 5 * 60_000, 3).perHour)
    }

    @Test fun `key reflects bitrate only for fixed ldac`() {
        fun key(config: CodecConfig) = AudioDevice("A", "a", current = config).historyKey()
        assertEquals(high, key(CodecConfig(Codec.LDAC, 2, 4, 2, LdacQuality.HIGH)))
        assertEquals("LDAC adaptive", key(CodecConfig(Codec.LDAC, 2, 4, 2, LdacQuality.ADAPTIVE))!!.label())
        assertEquals("AAC", key(CodecConfig(Codec.AAC, 1, 1, 2, 133))!!.label())
        assertNull(AudioDevice("A", "a").historyKey())
    }

    @Test fun `playing time counts encoder ticks, so pauses are excluded`() {
        // Two of these three minutes were silence.
        val sample = sampleBetween(LinkCounters(0, 1000, 0, 0, 0, 0, 990), LinkCounters(180_000, 4000, 0, 0, 27, 1, 990))
        assertEquals(60_000, sample.playedMs)
        assertEquals(1, sample.newDropouts)
    }

    @Test fun `duration labels`() {
        assertEquals(listOf("under 1 min", "5 min", "2 h 5 min"), listOf(30_000L, 300_000L, 125 * 60_000L).map(::durationLabel))
    }
}
