package app.codecswitcher

/**
 * Bluetooth send-queue counters from the system report. Android restarts them from zero now and then,
 * but not with every playback, so only differences between readings are meaningful.
 */
data class LinkCounters(
    val timeMs: Long,
    /** Encoder ticks, one per 20 ms of LDAC audio. */
    val enqueued: Long,
    val sent: Long,
    val flushed: Long,
    val dropped: Long,
    val dropouts: Long,
    /** LDAC's current encoder bitrate; null for other codecs. */
    val encoderKbps: Int? = null,
    /** Packets waiting to be sent, reported for LDAC only. */
    val waiting: Int = 0,
)

data class LinkSample(
    val timeMs: Long,
    val durationMs: Long,
    /** Audio encoded in the interval; exact for LDAC only. */
    val playedMs: Long,
    val streaming: Boolean,
    /** Null when it cannot be worked out: not LDAC, or audio started or stopped in the interval. */
    val sentKbps: Int?,
    val targetKbps: Int?,
    val waiting: Int,
    val newDrops: Long,
    val newDropouts: Long,
)

enum class LinkHealth { IDLE, STABLE, STRUGGLING, DROPPING }

private const val LDAC_TICK_MS = 20.0

/** LDAC fills each packet with 660 bytes of audio whatever the bitrate: 2 x 330, 3 x 220, 6 x 110. */
private const val LDAC_PACKET_BITS = 660 * 8

/** Below this share of expected encoder ticks, audio was not playing for the whole interval. */
private const val FULL_INTERVAL = 0.9

/** The queue is emptied, causing a dropout, at about 27 packets. */
private const val QUEUE_WARNING = 12
private const val RECENT_DROP_MS = 10_000L
private const val STRUGGLE_MS = 60_000L

private val linkSections = setOf("A2DP State:", "A2DP Codecs State:", "A2DP LDAC State:")

/** Keeps the few lines [parseLinkCounters] needs out of a report of about 160 KB. */
fun extractLinkSections(lines: Sequence<String>): String = buildString {
    var keeping = false
    for (line in lines) {
        if (line in linkSections) keeping = true
        if (keeping) append(line).append('\n')
        if (line.isEmpty()) keeping = false
    }
}

fun parseLinkCounters(report: String, timeMs: Long): LinkCounters? {
    fun section(title: String): String? = report.substringAfter("$title:\n", "").substringBefore("\n\n").ifEmpty { null }
    fun numbers(text: String, label: String): List<Long>? =
        text.lineSequence().firstOrNull { it.trim().startsWith(label) }
            ?.substringAfterLast(':')?.split('/')?.map { it.trim().toLongOrNull() ?: return null }

    val queue = section("A2DP State") ?: return null
    val flow = numbers(queue, "Counts (enqueue/dequeue/readbuf)")?.takeIf { it.size == 3 } ?: return null
    val losses = numbers(queue, "Counts (flushed/dropped/dropouts)")?.takeIf { it.size == 3 } ?: return null
    val isLdac = section("A2DP Codecs State")?.contains("Current Codec: LDAC") == true
    val ldac = if (isLdac) section("A2DP LDAC State") else null
    return LinkCounters(
        timeMs = timeMs,
        enqueued = flow[0],
        sent = flow[1],
        flushed = losses[0],
        dropped = losses[1],
        dropouts = losses[2],
        encoderKbps = ldac?.let { numbers(it, "LDAC transmission bitrate") }?.firstOrNull()?.toInt()?.takeIf { it > 0 },
        waiting = ldac?.let { numbers(it, "LDAC saved transmit queue length") }?.firstOrNull()?.toInt() ?: 0,
    )
}

fun sampleBetween(before: LinkCounters, now: LinkCounters): LinkSample {
    val restarted = now.enqueued < before.enqueued || now.sent < before.sent
    val elapsedMs = (now.timeMs - before.timeMs).coerceAtLeast(1)
    val ticks = if (restarted) now.enqueued else now.enqueued - before.enqueued
    val playedThroughout = !restarted && ticks * LDAC_TICK_MS >= elapsedMs * FULL_INTERVAL
    return LinkSample(
        timeMs = now.timeMs,
        durationMs = elapsedMs,
        playedMs = (ticks * LDAC_TICK_MS).toLong().coerceAtMost(elapsedMs),
        streaming = ticks > 0,
        sentKbps = if (now.encoderKbps != null && playedThroughout) {
            // The sent counter occasionally jumps by more than the queue can hold, so cap it.
            ((now.sent - before.sent) * LDAC_PACKET_BITS / elapsedMs).toInt().coerceAtMost(now.encoderKbps)
        } else {
            null
        },
        targetKbps = now.encoderKbps,
        waiting = now.waiting,
        newDrops = if (restarted) now.dropped else now.dropped - before.dropped,
        newDropouts = if (restarted) now.dropouts else now.dropouts - before.dropouts,
    )
}

/** The last two minutes of samples, kept while moving between screens. Shared by the home screen and the test. */
class LinkHistory {
    private var previous: LinkCounters? = null
    private var samples = emptyList<LinkSample>()

    /** Null until there are two readings close enough together to compare. */
    @Synchronized
    fun add(counters: LinkCounters): List<LinkSample>? {
        val before = previous
        previous = counters
        samples = samples.filter { counters.timeMs - it.timeMs <= HISTORY_MS }
        // After a longer break there is no telling when in it a dropout happened.
        if (before == null || counters.timeMs - before.timeMs > MAX_GAP_MS) return null
        samples = samples + sampleBetween(before, counters)
        return samples
    }

    companion object {
        const val HISTORY_MS = 120_000L
        private const val MAX_GAP_MS = 10_000L
    }
}

fun healthOf(samples: List<LinkSample>): LinkHealth {
    val last = samples.lastOrNull() ?: return LinkHealth.IDLE
    if (!last.streaming) return LinkHealth.IDLE
    fun droppedWithin(ms: Long) = samples.any { last.timeMs - it.timeMs <= ms && it.newDrops > 0 }
    return when {
        droppedWithin(RECENT_DROP_MS) -> LinkHealth.DROPPING
        droppedWithin(STRUGGLE_MS) || last.waiting >= QUEUE_WARNING -> LinkHealth.STRUGGLING
        else -> LinkHealth.STABLE
    }
}

/** Average over recent intervals, since single readings jitter with the time a report takes. */
fun recentSentKbps(samples: List<LinkSample>): Int? =
    samples.takeLast(4).mapNotNull { it.sentKbps }.takeIf { it.isNotEmpty() }?.average()?.toInt()
