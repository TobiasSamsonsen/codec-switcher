package app.codecswitcher

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What was in use, for grouping. [kbps] is null when the codec varies the bitrate itself. */
@Serializable
data class HistoryKey(val address: String, val type: Int, val kbps: Int?)

/** Totals for one device, codec and bitrate on one day. */
@Serializable
data class HistoryEntry(
    val day: Long,
    val key: HistoryKey,
    val playedMs: Long,
    val dropouts: Long,
    val lostPackets: Long,
)

const val HISTORY_DAYS = 90L

/** Below this, a per-hour figure would mostly be noise. */
private const val MIN_RATE_MS = 30 * 60_000L

fun AudioDevice.historyKey(): HistoryKey? = current?.let {
    HistoryKey(address, it.type, if (it.type == Codec.LDAC) LdacQuality.kbps(it.specific, it.sampleRates) else null)
}

fun HistoryKey.label(): String = when {
    type != Codec.LDAC -> Codec.name(type)
    kbps == null -> "LDAC adaptive"
    else -> "LDAC $kbps kbps"
}

/** Adds to the matching day's totals and forgets days older than [HISTORY_DAYS]. */
fun List<HistoryEntry>.plusPeriod(added: HistoryEntry): List<HistoryEntry> {
    val same = firstOrNull { it.day == added.day && it.key == added.key }
    val merged = if (same == null) {
        added
    } else {
        same.copy(
            playedMs = same.playedMs + added.playedMs,
            dropouts = same.dropouts + added.dropouts,
            lostPackets = same.lostPackets + added.lostPackets,
        )
    }
    return filter { it !== same && it.day > added.day - HISTORY_DAYS } + merged
}

data class HistorySummary(val key: HistoryKey, val playedMs: Long, val dropouts: Long) {
    val perHour: Double? get() = if (playedMs >= MIN_RATE_MS) dropouts * 3_600_000.0 / playedMs else null
}

/** One line per codec and bitrate, highest bitrate first. */
fun List<HistoryEntry>.summarize(address: String, fromDay: Long): List<HistorySummary> =
    filter { it.key.address == address && it.day >= fromDay }
        .groupBy { it.key }
        .map { (key, entries) -> HistorySummary(key, entries.sumOf { it.playedMs }, entries.sumOf { it.dropouts }) }
        .sortedWith(compareByDescending<HistorySummary> { it.key.type }.thenByDescending { it.key.kbps ?: 0 })

fun durationLabel(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "under 1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

private val Context.historyData by preferencesDataStore("history")

/** Kept apart from the settings, which would otherwise be rewritten every minute of playback. */
class HistoryStore(private val context: Context) {
    private val key = stringPreferencesKey("entries_json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(HistoryEntry.serializer())

    val entries: Flow<List<HistoryEntry>> = context.historyData.data.map { decode(it[key]) }

    suspend fun add(entry: HistoryEntry) = update { it.plusPeriod(entry) }

    suspend fun clear(address: String) = update { all -> all.filter { it.key.address != address } }

    private suspend fun update(transform: (List<HistoryEntry>) -> List<HistoryEntry>) {
        context.historyData.edit { it[key] = json.encodeToString(serializer, transform(decode(it[key]))) }
    }

    private fun decode(raw: String?): List<HistoryEntry> =
        raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
}
