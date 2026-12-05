package com.lagradost.cloudstream3.plugins

/**
 * Optional JVM provider capability. Each section owns independent settings.
 * All data in this contract is public configuration. Never supply credentials,
 * cookies, personal information or other secrets, including in status values.
 */
interface ProviderSettings {
    fun describeSettings(): ProviderSettingsSchema
    fun applySettings(section: String, values: Map<String, String>)
    fun performSettingsAction(section: String, action: String, values: Map<String, String>)
    fun settingsStatus(section: String, key: String): String
}

data class ProviderSettingsSchema(val version: Int, val sections: List<ProviderSettingsSection>)

/** A null providerName makes the section available to all providers in the package. */
data class ProviderSettingsSection(
    val key: String,
    val title: String,
    val providerName: String?,
    val fields: List<ProviderSetting>,
)

sealed interface ProviderSetting {
    val key: String
    val label: String

    data class Switch(override val key: String, override val label: String, val default: Boolean) : ProviderSetting
    data class Selection(
        override val key: String,
        override val label: String,
        val options: Map<String, String>,
        val default: String,
    ) : ProviderSetting

    /** Public text such as a display label. Values may be saved in the host profile. */
    data class PublicText(
        override val key: String,
        override val label: String,
        val default: String,
        val maxLength: Int,
    ) : ProviderSetting

    data class Status(override val key: String, override val label: String) : ProviderSetting
    data class Action(override val key: String, override val label: String) : ProviderSetting
}
