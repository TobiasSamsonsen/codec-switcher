package app.codecswitcher

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothDevice
import android.os.Build
import android.util.Log
import java.lang.reflect.InvocationTargetException

data class CodecStatus(val current: CodecConfig?, val selectable: List<CodecConfig>)

/**
 * The hidden BluetoothA2dp calls behind Developer options' codec settings. The system accepts them
 * from an app holding BLUETOOTH_CONNECT that has a companion-device link to the headset, and throws
 * [SecurityException] otherwise.
 */
@SuppressLint("MissingPermission")
class A2dpApi(private val proxy: BluetoothA2dp) {

    val connectedDevices: List<BluetoothDevice> get() = proxy.connectedDevices

    /** Null when unknown; ROMs may rename or remove hidden methods. */
    fun activeDevice(): BluetoothDevice? =
        runCatching { call("getActiveDevice") as BluetoothDevice? }
            .onFailure { Log.w(TAG, "getActiveDevice failed", it) }
            .getOrNull()

    fun status(device: BluetoothDevice): CodecStatus? = rawStatus(device)?.let { status ->
        CodecStatus(
            current = status.codecConfig?.toModel(),
            selectable = status.codecsSelectableCapabilities.map { it.toModel() },
        )
    }

    fun request(device: BluetoothDevice, target: CodecConfig) {
        // Vendor codecs are identified by an extended type, so carry it over from the capability.
        val capability = rawStatus(device)?.codecsSelectableCapabilities?.firstOrNull { it.type() == target.type }
        val builder = BluetoothCodecConfig.Builder()
        @Suppress("DEPRECATION")
        builder.setCodecType(target.type)
        if (Build.VERSION.SDK_INT >= 35) capability?.extendedCodecType?.let(builder::setExtendedCodecType)
        val config = builder
            .setCodecPriority(BluetoothCodecConfig.CODEC_PRIORITY_HIGHEST)
            .setSampleRate(target.sampleRates)
            .setBitsPerSample(target.bits)
            .setChannelMode(target.channels)
            .setCodecSpecific1(target.specific)
            .build()
        call("setCodecConfigPreference", BluetoothDevice::class.java to device, BluetoothCodecConfig::class.java to config)
    }

    private fun rawStatus(device: BluetoothDevice) =
        call("getCodecStatus", BluetoothDevice::class.java to device) as BluetoothCodecStatus?

    private fun call(name: String, vararg args: Pair<Class<*>, Any>): Any? = try {
        BluetoothA2dp::class.java
            .getMethod(name, *args.map { it.first }.toTypedArray())
            .invoke(proxy, *args.map { it.second }.toTypedArray())
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }

    @Suppress("DEPRECATION")
    private fun BluetoothCodecConfig.type(): Int = codecType

    private fun BluetoothCodecConfig.toModel() = CodecConfig(
        type = type(),
        sampleRates = sampleRate,
        bits = bitsPerSample,
        channels = channelMode,
        specific = codecSpecific1,
        systemName = if (Build.VERSION.SDK_INT >= 35) extendedCodecType?.codecName else null,
    )

    private companion object {
        const val TAG = "A2dpApi"
    }
}
