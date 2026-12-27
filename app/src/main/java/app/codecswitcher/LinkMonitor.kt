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
    private val history = LinkHistory()

    val state: Flow<LinkState> = flow {
        var streaming = true
        while (currentCoroutineContext().isActive) {
            if (!context.canReadLink()) {
                emit(LinkState.NotPermitted)
            } else {
                val counters = read()
                val samples = counters?.let(history::add)
                emit(
                    when {
                        counters == null -> LinkState.Unsupported
                        samples == null -> LinkState.Loading
                        else -> LinkState.Ready(samples)
                    },
                )
                streaming = samples?.last()?.streaming != false
            }
            delay(if (streaming || audio.isMusicActive) INTERVAL_MS else IDLE_INTERVAL_MS)
        }
    }.flowOn(Dispatchers.IO)

    /** Like [read], but also adds to what the home screen shows. */
    fun readAndRecord(): LinkCounters? = read()?.also(history::add)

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
        const val INTERVAL_MS = 2_000L
        private const val IDLE_INTERVAL_MS = 5_000L
    }
}
