package app.codecswitcher

import kotlinx.serialization.Serializable

/**
 * A codec configuration. In a capability, [sampleRates] and [bits] are bit masks of everything
 * supported; in an active configuration each holds a single bit. 0 means "unspecified".
 */
@Serializable
data class CodecConfig(
    val type: Int,
    val sampleRates: Int = 0,
    val bits: Int = 0,
    val channels: Int = 0,
    /** Codec-specific value 1. For LDAC this is the bitrate mode, see [LdacQuality]. */
    val specific: Long = 0,
    /** Name reported by the system, used for vendor codecs this app does not know. */
    val systemName: String? = null,
)

/** What the user wants for one device. 0 means "let Android choose". */
@Serializable
data class Profile(
    val enabled: Boolean = true,
    val type: Int,
    val sampleRate: Int = 0,
    val bits: Int = 0,
    val ldacQuality: Long = 0,
)

// Values below mirror android.bluetooth.BluetoothCodecConfig, kept free of Android types so the
// decision logic runs in plain JVM tests.
object Codec {
    const val SBC = 0
    const val AAC = 1
    const val APTX = 2
    const val APTX_HD = 3
    const val LDAC = 4
    const val LC3 = 5
    const val OPUS = 6

    private const val RATE_44_48 = 0b11

    /** Typical capabilities, offered until the real ones have been read from the device. */
    val typical = listOf(
        CodecConfig(LDAC, sampleRates = 0b1111, bits = 0b111),
        CodecConfig(APTX_HD, sampleRates = RATE_44_48, bits = 0b010),
        CodecConfig(APTX, sampleRates = RATE_44_48, bits = 0b001),
        CodecConfig(AAC, sampleRates = RATE_44_48, bits = 0b001),
        CodecConfig(SBC, sampleRates = RATE_44_48, bits = 0b001),
    )

    fun name(type: Int, systemName: String? = null): String = when (type) {
        SBC -> "SBC"
        AAC -> "AAC"
        APTX -> "aptX"
        APTX_HD -> "aptX HD"
        LDAC -> "LDAC"
        LC3 -> "LC3"
        OPUS -> "Opus"
        else -> systemName?.takeIf { it.isNotBlank() } ?: "Vendor codec $type"
    }
}

object SampleRate {
    private val hz = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)

    fun hz(flag: Int): Int? = hz.withIndex().firstOrNull { (i, _) -> flag == 1 shl i }?.value
    fun split(mask: Int): List<Int> = hz.indices.map { 1 shl it }.filter { mask and it != 0 }
    fun label(flag: Int): String {
        val value = hz(flag) ?: return "Unknown"
        return if (value % 1000 == 0) "${value / 1000} kHz" else "${value / 1000}.${value % 1000 / 100} kHz"
    }
}

object BitDepth {
    fun split(mask: Int): List<Int> = listOf(1, 2, 4).filter { mask and it != 0 }
    fun label(flag: Int): String = when (flag) {
        1 -> "16-bit"
        2 -> "24-bit"
        4 -> "32-bit"
        else -> "Unknown"
    }
}

fun channelLabel(flag: Int): String = when (flag) {
    1 -> "Mono"
    2 -> "Stereo"
    else -> "Unknown"
}

object LdacQuality {
    const val HIGH = 1000L
    const val STANDARD = 1001L
    const val MOBILE = 1002L
    const val ADAPTIVE = 1003L
    val all = listOf(HIGH, STANDARD, MOBILE, ADAPTIVE)

    /** LDAC runs at a lower bitrate for the 44.1 kHz family than for the 48 kHz family. */
    fun kbps(quality: Long, sampleRate: Int): Int? {
        val is441Family = (SampleRate.hz(sampleRate) ?: 48_000) % 44_100 == 0
        return when (quality) {
            HIGH -> if (is441Family) 909 else 990
            STANDARD -> if (is441Family) 606 else 660
            MOBILE -> if (is441Family) 303 else 330
            else -> null
        }
    }

    fun label(quality: Long, sampleRate: Int): String =
        kbps(quality, sampleRate)?.let { "$it kbps" } ?: "Adaptive"
}

/**
 * Bitrate for the active configuration. Android exposes no measured throughput, so this is the
 * codec's nominal rate for the reported settings, worded as approximate where the codec varies it.
 */
fun CodecConfig.bitrateLabel(): String {
    val is48 = SampleRate.hz(sampleRates) == 48_000
    return when (type) {
        Codec.LDAC -> LdacQuality.kbps(specific, sampleRates)?.let { "$it kbps" }
            ?: "Adaptive, up to ${LdacQuality.kbps(LdacQuality.HIGH, sampleRates)} kbps"
        Codec.APTX -> if (is48) "384 kbps" else "352 kbps"
        Codec.APTX_HD -> if (is48) "576 kbps" else "529 kbps"
        Codec.SBC -> if (is48) "Up to about 345 kbps" else "Up to about 328 kbps"
        Codec.AAC -> "Variable, up to about 320 kbps"
        else -> "Not reported"
    }
}

/** The request to send for a profile, plus any settings the device cannot honour. */
data class Plan(val target: CodecConfig, val unsupported: List<String>)

/** Returns null when the device does not currently offer the codec at all. */
fun Profile.planFor(selectable: List<CodecConfig>): Plan? {
    val capability = selectable.firstOrNull { it.type == type } ?: return null
    val unsupported = mutableListOf<String>()
    val rate = sampleRate.takeIf { it == 0 || capability.sampleRates and it != 0 }
        ?: 0.also { unsupported += SampleRate.label(sampleRate) }
    val depth = bits.takeIf { it == 0 || capability.bits and it != 0 }
        ?: 0.also { unsupported += BitDepth.label(bits) }
    return Plan(
        CodecConfig(type, rate, depth, specific = if (type == Codec.LDAC) ldacQuality else 0),
        unsupported,
    )
}

/** Whether this active configuration satisfies [target], ignoring anything left unspecified. */
fun CodecConfig.satisfies(target: CodecConfig): Boolean =
    type == target.type &&
        (target.sampleRates == 0 || sampleRates == target.sampleRates) &&
        (target.bits == 0 || bits == target.bits) &&
        (target.specific == 0L || specific == target.specific)

/**
 * Android accepts a new LDAC bitrate during playback but the encoder ignores it until it restarts,
 * which a sample rate change forces. If only the bitrate would change, this is the configuration to
 * pass through on the way to [target]; null if no detour is needed or possible.
 */
fun restartStep(current: CodecConfig?, target: CodecConfig, selectable: List<CodecConfig>): CodecConfig? {
    if (current == null || current.type != Codec.LDAC || target.type != Codec.LDAC) return null
    if (target.specific == 0L || target.specific == current.specific) return null
    if (target.sampleRates != 0 && target.sampleRates != current.sampleRates) return null
    val rates = selectable.firstOrNull { it.type == Codec.LDAC }?.sampleRates ?: return null
    val others = SampleRate.split(rates).filter { it != current.sampleRates }
    val hz = SampleRate.hz(current.sampleRates) ?: return null
    // Stay in the same family (48 and 96, or 44.1 and 88.2) where possible.
    val rate = others.firstOrNull { SampleRate.hz(it)!! % 44_100 == 0 == (hz % 44_100 == 0) } ?: others.firstOrNull()
    return rate?.let { current.copy(sampleRates = it, specific = target.specific) }
}
