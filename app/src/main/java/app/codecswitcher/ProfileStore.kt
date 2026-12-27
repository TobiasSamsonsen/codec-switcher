package app.codecswitcher

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Settings(
    val autoSwitch: Boolean = true,
    val recordHistory: Boolean = true,
    /** Keyed by Bluetooth address. */
    val profiles: Map<String, Profile> = emptyMap(),
    /** Last capabilities read per device, so profiles can be edited while it is disconnected. */
    val capabilities: Map<String, List<CodecConfig>> = emptyMap(),
)

private val Context.dataStore by preferencesDataStore("settings")

class ProfileStore(private val context: Context) {
    private val key = stringPreferencesKey("settings_json")
    private val json = Json { ignoreUnknownKeys = true }

    val settings: Flow<Settings> = context.dataStore.data.map { decode(it[key]) }

    suspend fun current(): Settings = settings.first()

    suspend fun update(transform: (Settings) -> Settings) {
        context.dataStore.edit { it[key] = json.encodeToString(Settings.serializer(), transform(decode(it[key]))) }
    }

    private fun decode(raw: String?): Settings =
        raw?.let { runCatching { json.decodeFromString(Settings.serializer(), it) }.getOrNull() } ?: Settings()
}
