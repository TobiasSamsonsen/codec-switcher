package app.codecswitcher

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface TestState {
    data object Idle : TestState
    data class Running(
        val measuredMs: Long,
        val totalMs: Long,
        val playing: Boolean,
        val dropouts: Long,
    ) : TestState
    data class Done(val advice: Advice, val sampleRate: Int) : TestState
    data class Failed(val reason: String) : TestState
}

/**
 * Runs LDAC at its highest bitrate for a while, then restores the previous configuration and
 * recommends a bitrate. Lives outside the activity so it survives rotation and the screen turning off.
 */
class StabilityTest(private val context: Context, private val monitor: CodecMonitor, private val link: LinkMonitor) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private val _state = MutableStateFlow<TestState>(TestState.Idle)
    val state: StateFlow<TestState> = _state.asStateFlow()

    fun start(address: String, totalMs: Long) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            _state.value = TestState.Running(0, totalMs, playing = true, dropouts = 0)
            MonitorService.start(context)
            _state.value = run(address, totalMs)
        }
    }

    /** Stops a running test, restoring the codec, and clears any result. */
    fun reset() {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            _state.value = TestState.Idle
        }
    }

    private fun current(address: String) = monitor.state.value.connected.firstOrNull { it.address == address }?.current

    private suspend fun run(address: String, totalMs: Long): TestState {
        val before = current(address) ?: return TestState.Failed("The device is not connected.")
        val isLdac = before.type == Codec.LDAC
        val target = CodecConfig(
            type = Codec.LDAC,
            sampleRates = if (isLdac) before.sampleRates else 0,
            bits = if (isLdac) before.bits else 0,
            specific = LdacQuality.HIGH,
        )
        try {
            if (!monitor.setTemporarily(address, target)) {
                return TestState.Failed("Could not switch to LDAC's highest bitrate.")
            }
            delay(SETTLE_MS)
            val sampleRate = current(address)?.sampleRates ?: target.sampleRates
            val samples = measure(address, totalMs) ?: return TestState.Failed(
                if (current(address) == null) "The device disconnected during the test." else "No music was playing, so there was nothing to measure.",
            )
            val advice = adviseFrom(samples, sampleRate) ?: return TestState.Failed("Nothing could be measured.")
            return TestState.Done(advice, sampleRate)
        } finally {
            withContext(NonCancellable) {
                // 0 means the bitrate mode was never set, which LDAC treats as adaptive.
                val specific = if (isLdac && before.specific == 0L) LdacQuality.ADAPTIVE else before.specific
                if (current(address) != null) monitor.setTemporarily(address, before.copy(specific = specific))
            }
        }
    }

    /** Null if the device went away or nothing played for too long. */
    private suspend fun measure(address: String, totalMs: Long): List<LinkSample>? {
        val samples = mutableListOf<LinkSample>()
        var previous = withContext(Dispatchers.IO) { link.readAndRecord() }
        var measuredMs = 0L
        var idleMs = 0L
        while (measuredMs < totalMs) {
            delay(LinkMonitor.INTERVAL_MS)
            if (current(address) == null) return null
            val now = withContext(Dispatchers.IO) { link.readAndRecord() }
            val sample = if (previous != null && now != null) sampleBetween(previous, now) else null
            previous = now
            val measured = sample?.sentKbps != null
            // Kept even when the bitrate is unknown, so that no dropout goes uncounted.
            if (sample != null && sample.streaming) samples += sample
            if (measured) {
                measuredMs += sample.durationMs
                idleMs = 0
            } else {
                idleMs += LinkMonitor.INTERVAL_MS
                if (idleMs >= IDLE_LIMIT_MS) return null
            }
            _state.value = TestState.Running(measuredMs, totalMs, measured, samples.sumOf { it.newDropouts })
        }
        return samples
    }

    private companion object {
        const val SETTLE_MS = 3_000L
        const val IDLE_LIMIT_MS = 120_000L
    }
}
