package com.lagradost.cloudstream4

import androidx.compose.runtime.Composable
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.storage.PlatformPaths
import java.io.File

/**
 * Global persistent settings instance for Desktop targets backed by JsonPreferenceStore
 */
internal val settings: AppSettings by lazy {
    val settingsFile = File(PlatformPaths.configDir, "settings.json")
    AppSettings(preferences = JsonPreferenceStore(settingsFile))
}

@Composable
actual fun rememberAppSettings(): AppSettings {
    return settings
}

fun AppSettings(): AppSettings {
    return settings
}
