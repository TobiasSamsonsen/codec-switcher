package app.codecswitcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Numbers are from a Pixel 11 Pro streaming LDAC at 990 kbps to a WH-1000XM4. */
class LinkStatsTest {
    private val report = """
        |A2DP State:
        |  TxQueue:
        |  Counts (enqueue/dequeue/readbuf)                        : 851 / 3083 / 3712
        |  Counts (flushed/dropped/dropouts)                       : 0 / 27 / 1
        |  Counts (max dropped)                                    : 27
        |
        |A2DP Codecs State:
        |  Current Codec: LDAC
        |
        |A2DP LDAC State:
        |  LDAC quality mode                                       : HIGH
        |  LDAC transmission bitrate (Kbps)                        : 990
        |  LDAC saved transmit queue length                        : 13
        |  Packet counts (expected/dropped)                        : 3344 / 0
        |
        |A2DP AAC State:
        |""".trimMargin()

    private val start = LinkCounters(1_260_288, 538, 1937, 0, 0, 0, 990)
    private val end = LinkCounters(1_274_849, 1265, 4608, 0, 54, 2, 990)

    @Test fun `parses the send queue, not LDAC's own drop count`() {
        assertEquals(LinkCounters(5, 851, 3083, 0, 27, 1, 990, 13), parseLinkCounters(report, 5))
    }

    @Test fun `extracting sections drops the rest without changing the result`() {
        val full = "Bluetooth Status\n  enabled: true\n\n$report\n  Priority: 1\n\nMore\n"
        val extracted = extractLinkSections(full.lineSequence())
        assertEquals(parseLinkCounters(full, 5), parseLinkCounters(extracted, 5))
        assertTrue("AAC" !in extracted && "enabled" !in extracted)
    }

    @Test fun `other codecs have no encoder bitrate`() {
        val counters = parseLinkCounters(report.replace("Current Codec: LDAC", "Current Codec: AAC"), 5)!!
        assertNull(counters.encoderKbps)
        assertEquals(0, counters.waiting)
    }

    @Test fun `unknown report format is rejected`() {
        assertNull(parseLinkCounters("Permission Denial: can't dump", 0))
        assertNull(parseLinkCounters(report.replace("0 / 27 / 1", "n/a"), 0))
    }

    @Test fun `sent plus dropped accounts for the encoder bitrate`() {
        val sample = sampleBetween(start, end)
        assertEquals(968, sample.sentKbps)
        val droppedKbps = 54 * 660 * 8 / (end.timeMs - start.timeMs)
        assertTrue(sample.sentKbps!! + droppedKbps in 980..1000)
        assertEquals(54, sample.newDrops)
        assertEquals(2, sample.newDropouts)
    }

    @Test fun `a jump in the sent counter does not exceed the encoder bitrate`() {
        val sample = sampleBetween(LinkCounters(0, 5771, 21394, 0, 54, 2, 990), LinkCounters(2110, 5876, 21926, 0, 54, 2, 990))
        assertEquals(990, sample.sentKbps)
        assertEquals(0, sample.newDrops)
    }

    @Test fun `no rate when audio stopped during the interval`() {
        val sample = sampleBetween(LinkCounters(0, 1367, 4969, 0, 54, 2, 990), LinkCounters(2177, 1369, 4969, 0, 54, 2, 990))
        assertNull(sample.sentKbps)
        assertEquals(0, sample.newDrops)
    }

    @Test fun `counter restart is a new playback, not negative drops`() {
        val sample = sampleBetween(end, LinkCounters(1_276_849, 39, 97, 0, 5, 1, 660))
        assertNull(sample.sentKbps)
        assertEquals(5, sample.newDrops)
        assertTrue(sample.streaming)
    }

    @Test fun `health follows recent drops and queue length`() {
        fun sample(time: Long, drops: Long = 0, waiting: Int = 0, streaming: Boolean = true) =
            LinkSample(time, 2_000, 2_000, streaming, 990, 990, waiting, drops, 0)
        assertEquals(LinkHealth.IDLE, healthOf(emptyList()))
        assertEquals(LinkHealth.IDLE, healthOf(listOf(sample(0, streaming = false))))
        assertEquals(LinkHealth.STABLE, healthOf(listOf(sample(0))))
        assertEquals(LinkHealth.STRUGGLING, healthOf(listOf(sample(0, waiting = 21))))
        assertEquals(LinkHealth.DROPPING, healthOf(listOf(sample(0, drops = 27), sample(4_000))))
        assertEquals(LinkHealth.STRUGGLING, healthOf(listOf(sample(0, drops = 27), sample(30_000))))
        assertEquals(LinkHealth.STABLE, healthOf(listOf(sample(0, drops = 27), sample(70_000))))
    }

    @Test fun `history survives a break without inventing a sample for it`() {
        fun at(seconds: Long, dropouts: Long) = LinkCounters(seconds * 1_000, seconds * 50, seconds * 187, 0, dropouts * 27, dropouts, 990)
        val history = LinkHistory()
        assertNull(history.add(at(0, 0)))
        assertEquals(1L, history.add(at(2, 1))!!.sumOf { it.newDropouts })
        assertNull(history.add(at(60, 5)))
        assertEquals(listOf(1L, 2L), history.add(at(62, 7))!!.map { it.newDropouts })
        assertNull(history.add(at(180, 7)))
        assertEquals(listOf(2L, 0L), history.add(at(182, 7))!!.map { it.newDropouts })
    }
}
