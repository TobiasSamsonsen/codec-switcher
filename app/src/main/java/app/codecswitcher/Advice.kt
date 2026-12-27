package app.codecswitcher

enum class Verdict { STABLE, EDGE, DROPS }

data class LevelResult(val quality: Long, val verdict: Verdict)

data class Advice(
    /** Highest bitrate first. Only the first is measured; the others are predicted from it. */
    val levels: List<LevelResult>,
    val dropouts: Long,
    /** The best bitrate worth using. */
    val quality: Long,
    /** Set when [quality] is right on the edge: the next bitrate down, which should hold. */
    val stable: Long?,
) {
    /** Even the lowest bitrate may not hold everywhere the user went. */
    val linkTooWeak get() = levels.last().verdict == Verdict.DROPS
}

private val ladder = listOf(LdacQuality.HIGH, LdacQuality.STANDARD, LdacQuality.MOBILE)

private const val HEADROOM = 1.25
private const val EDGE_SHARE = 0.05
private const val EDGE_DROPOUTS_PER_MINUTE = 1.0

/**
 * Rates each LDAC bitrate from a run at the highest one. While audio is being dropped, the link is
 * saturated, so the rate still getting through is roughly what it can carry at that moment.
 * Returns null if nothing usable was measured.
 */
fun adviseFrom(samples: List<LinkSample>, sampleRate: Int): Advice? {
    val measured = samples.filter { it.sentKbps != null }
    val totalMs = measured.sumOf { it.durationMs }
    if (totalMs == 0L) return null
    val saturated = measured.filter { it.newDrops > 0 }
    // Dropouts count even in intervals whose bitrate could not be worked out.
    val dropouts = samples.sumOf { it.newDropouts }

    val levels = ladder.map { quality ->
        val needed = checkNotNull(LdacQuality.kbps(quality, sampleRate))
        val verdict = if (quality == LdacQuality.HIGH) {
            when {
                samples.none { it.newDrops > 0 } -> Verdict.STABLE
                dropouts <= 1 || dropouts * 60_000.0 / totalMs <= EDGE_DROPOUTS_PER_MINUTE -> Verdict.EDGE
                else -> Verdict.DROPS
            }
        } else {
            val shortMs = saturated.filter { it.sentKbps!! < needed }.sumOf { it.durationMs }
            when {
                saturated.all { it.sentKbps!! >= needed * HEADROOM } -> Verdict.STABLE
                shortMs <= totalMs * EDGE_SHARE -> Verdict.EDGE
                else -> Verdict.DROPS
            }
        }
        LevelResult(quality, verdict)
    }
    val best = levels.indexOfFirst { it.verdict != Verdict.DROPS }.takeIf { it >= 0 } ?: levels.lastIndex
    val onEdge = levels[best].verdict == Verdict.EDGE
    return Advice(levels, dropouts, levels[best].quality, if (onEdge) levels.getOrNull(best + 1)?.quality else null)
}
