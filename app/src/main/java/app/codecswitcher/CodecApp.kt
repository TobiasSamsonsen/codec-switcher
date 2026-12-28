package app.codecswitcher

import android.app.Application
import android.content.Context
import org.lsposed.hiddenapibypass.HiddenApiBypass

class CodecApp : Application() {
    lateinit var store: ProfileStore
        private set
    lateinit var monitor: CodecMonitor
        private set
    lateinit var link: LinkMonitor
        private set
    lateinit var stabilityTest: StabilityTest
        private set
    lateinit var history: HistoryStore
        private set
    lateinit var recorder: DropRecorder
        private set

    val setup = AdbSetup(this)

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/", "Lcom/android/org/conscrypt/Conscrypt;")
    }

    override fun onCreate() {
        super.onCreate()
        store = ProfileStore(this)
        monitor = CodecMonitor(this, store)
        link = LinkMonitor(this)
        stabilityTest = StabilityTest(this, monitor, link)
        history = HistoryStore(this)
        recorder = DropRecorder(this, monitor, stabilityTest, link, store, history)
        monitor.start()
    }
}

/** Whether there is background work to do while a device is connected. */
fun Context.needsService(settings: Settings): Boolean =
    settings.autoSwitch || (settings.recordHistory && canReadLink())

val Context.codecApp: CodecApp get() = applicationContext as CodecApp
