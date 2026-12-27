package app.codecswitcher

import android.Manifest.permission.DUMP
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

fun Context.canReadLink(): Boolean = ContextCompat.checkSelfPermission(this, DUMP) == PERMISSION_GRANTED

/**
 * Adds dropouts to the history while [MonitorService] runs. Android's counters are running totals,
 * so a reading every few minutes misses nothing. Does no work at all while nothing is playing.
 */
class DropRecorder(
    private val context: Context,
    private val monitor: CodecMonitor,
    private val test: StabilityTest,
    private val link: LinkMonitor,
    private val settings: ProfileStore,
    private val history: HistoryStore,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val lock = Mutex()
    private var key: HistoryKey? = null
    private var before: LinkCounters? = null

    suspend fun run() {
        // The connection test forces the highest bitrate, so its dropouts would skew the history.
        val recorded = combine(monitor.state, test.state, settings.settings) { state, test, settings ->
            state.devices.firstOrNull { it.active }?.historyKey()
                .takeIf { settings.recordHistory && test !is TestState.Running && context.canReadLink() }
        }.distinctUntilChanged()

        recorded.collectLatest { next ->
            // Credit what played so far to the previous device and bitrate.
            settle()
            lock.withLock {
                key = next
                if (next == null) before = null else if (before == null) before = read()
            }
            if (next != null) recordWhilePlaying()
        }
    }

    /** Brings the history up to date, for when the user is about to look at it. */
    suspend fun settle() = withContext(NonCancellable) {
        lock.withLock {
            val key = key ?: return@withLock
            val now = read() ?: return@withLock
            val previous = before
            before = now
            if (previous == null) return@withLock
            val sample = sampleBetween(previous, now)
            if (!sample.streaming) return@withLock
            history.add(
                HistoryEntry(
                    day = LocalDate.now().toEpochDay(),
                    key = key,
                    // Encoder ticks give LDAC's exact playing time; other codecs are timed by the clock.
                    playedMs = if (key.type == Codec.LDAC) sample.playedMs else sample.durationMs,
                    dropouts = sample.newDropouts,
                    lostPackets = sample.newDrops,
                ),
            )
        }
    }

    private suspend fun recordWhilePlaying() {
        var idle = false
        playing().collectLatest { active ->
            if (active) {
                // Silence since the last reading is not listening time.
                if (idle) before = before?.copy(timeMs = SystemClock.elapsedRealtime())
                idle = false
                while (true) {
                    // Counted from the last reading, so pauses between songs do not postpone it.
                    val due = (before?.timeMs ?: SystemClock.elapsedRealtime()) + INTERVAL_MS
                    delay((due - SystemClock.elapsedRealtime()).coerceAtLeast(RETRY_MS))
                    settle()
                }
            } else {
                delay(STOPPED_MS)
                settle()
                idle = true
            }
        }
    }

    private fun playing(): Flow<Boolean> = callbackFlow {
        fun isPlaying(players: List<AudioPlaybackConfiguration>) = players.any {
            it.audioAttributes.usage in setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN)
        }
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                trySend(isPlaying(configs))
            }
        }
        audio.registerAudioPlaybackCallback(callback, Handler(Looper.getMainLooper()))
        trySend(isPlaying(audio.activePlaybackConfigurations))
        awaitClose { audio.unregisterAudioPlaybackCallback(callback) }
    }.conflate().distinctUntilChanged()

    private suspend fun read() = withContext(Dispatchers.IO) { link.read() }

    private companion object {
        const val INTERVAL_MS = 5 * 60_000L
        const val RETRY_MS = 10_000L
        const val STOPPED_MS = 5_000L
    }
}
