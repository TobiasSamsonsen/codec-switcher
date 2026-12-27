package app.codecswitcher

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

sealed interface LinkState {
    /** Needs the one-time adb grant. */
    data object NotPermitted : LinkState
    data object Loading : LinkState
    data object Unsupported : LinkState
    data class Ready(val samples: List<LinkSample>) : LinkState
}

/** Reads the system Bluetooth report. Nothing runs unless the returned flow is being collected. */
class LinkMonitor(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    val state: Flow<LinkState> = flow {
        var previous: LinkCounters? = null
        var samples = emptyList<LinkSample>()
        while (currentCoroutineContext().isActive) {
            if (!context.canReadLink()) {
                emit(LinkState.NotPermitted)
            } else {
                val counters = read()
                val before = previous
                when {
                    counters == null -> emit(LinkState.Unsupported)
                    before == null -> emit(LinkState.Loading)
                    else -> {
                        samples = (samples + sampleBetween(before, counters))
                            .filter { counters.timeMs - it.timeMs <= HISTORY_MS }
                        emit(LinkState.Ready(samples))
                    }
                }
                previous = counters
            }
            val streaming = samples.lastOrNull()?.streaming != false
            delay(if (streaming || audio.isMusicActive) INTERVAL_MS else IDLE_INTERVAL_MS)
        }
    }.flowOn(Dispatchers.IO)

    /** Blocking; null if the report could not be read. */
    fun read(): LinkCounters? = try {
        val time = SystemClock.elapsedRealtime()
        val process = ProcessBuilder("/system/bin/dumpsys", "-t", "5", "bluetooth_manager").redirectErrorStream(true).start()
        // Read to the end even though little is kept: closing early would break the pipe under Bluetooth.
        val report = process.inputStream.bufferedReader().useLines(::extractLinkSections)
        process.waitFor(1, TimeUnit.SECONDS)
        parseLinkCounters(report, time)
    } catch (e: IOException) {
        Log.w("LinkMonitor", "Reading the Bluetooth report failed", e)
        null
    }

    companion object {
        const val HISTORY_MS = 120_000L
        const val INTERVAL_MS = 2_000L
        private const val IDLE_INTERVAL_MS = 5_000L
    }
}
