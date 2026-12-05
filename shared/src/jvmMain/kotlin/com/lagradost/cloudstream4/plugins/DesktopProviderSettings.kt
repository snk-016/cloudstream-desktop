package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.plugins.ProviderSetting
import com.lagradost.cloudstream3.plugins.ProviderSettings
import com.lagradost.cloudstream3.plugins.ProviderSettingsSection
import java.io.File
import kotlinx.serialization.json.Json

class DesktopProviderSettings internal constructor(
    private val directory: File,
    private val write: (File, String) -> Unit,
) {
    class Panel internal constructor(
        internal val file: File,
        internal val plugin: ProviderSettings,
        val sections: List<ProviderSettingsSection>,
    ) {
        val hasLiveStatus: Boolean get() = plugin is com.lagradost.cloudstream4.accounts.YoutubeAccountSettings
    }

    data class State(val values: Map<String, Map<String, String>>, val statuses: Map<String, Map<String, String>>)

    internal fun attach(plugin: ProviderSettings, identity: String): Panel? {
        val schema = plugin.describeSettings()
        if (schema.version != 1 || schema.sections.size !in 1..32) return null
        val sections = schema.sections.map { section ->
            section.copy(fields = section.fields.map {
                if (it is ProviderSetting.Selection) it.copy(options = it.options.toMap()) else it
            })
        }
        if (sections.map { it.key }.distinct().size != sections.size ||
            sections.any { section ->
                !validKey(section.key) || section.title.isBlank() || section.fields.size !in 1..64 ||
                    section.fields.map { it.key }.distinct().size != section.fields.size ||
                    section.fields.any { field ->
                        !validKey(field.key) || field.label.isBlank() || when (field) {
                            is ProviderSetting.Selection -> field.options.size !in 1..64 ||
                                field.default !in field.options || field.options.keys.any { !validKey(it) }
                            is ProviderSetting.PublicText -> field.maxLength !in 1..256 ||
                                !accepts(field, field.default)
                            else -> false
                        }
                    }
            }) return null
        return Panel(File(directory, "$identity.json"), plugin, sections).also { panel ->
            values(panel).forEach(plugin::applySettings)
        }
    }

    internal fun snapshot(panel: Panel): State = State(
        values(panel),
        panel.sections.associate { section ->
            section.key to section.fields.filterIsInstance<ProviderSetting.Status>().associate { field ->
                field.key to panel.plugin.settingsStatus(section.key, field.key).take(256)
            }
        }
    )

    internal fun save(panel: Panel, changes: Map<String, Map<String, String>>) {
        val previous = values(panel)
        val updated = previous.toMutableMap()
        changes.forEach { (key, input) ->
            val section = panel.sections.single { it.key == key }
            val fields = section.fields.associateBy { it.key }
            require(input.all { (id, value) -> fields[id]?.let { accepts(it, value) } == true })
            updated[key] = previous.getValue(key) + input
        }
        if (updated == previous) return
        val changed = updated.filter { (key, value) -> previous[key] != value }
        try {
            changed.forEach(panel.plugin::applySettings)
            write(panel.file, Json.encodeToString(updated.toMap()))
        } catch (failure: Exception) {
            changed.keys.forEach { key -> runCatching { panel.plugin.applySettings(key, previous.getValue(key)) } }
            throw failure
        }
    }

    internal fun action(panel: Panel, sectionKey: String, action: String) {
        val section = panel.sections.single { it.key == sectionKey }
        require(section.fields.any { it is ProviderSetting.Action && it.key == action })
        panel.plugin.performSettingsAction(sectionKey, action, values(panel).getValue(sectionKey))
    }

    private fun values(panel: Panel): Map<String, Map<String, String>> {
        val saved = runCatching {
            if (panel.file.length() > 1024 * 1024) emptyMap()
            else Json.decodeFromString<Map<String, Map<String, String>>>(panel.file.readText())
        }.getOrDefault(emptyMap())
        return panel.sections.associate { section ->
            section.key to section.fields.mapNotNull { field ->
                val default = when (field) {
                    is ProviderSetting.Switch -> field.default.toString()
                    is ProviderSetting.Selection -> field.default
                    is ProviderSetting.PublicText -> field.default
                    else -> null
                }
                default?.let {
                    field.key to (saved[section.key]?.get(field.key)?.takeIf { accepts(field, it) } ?: it)
                }
            }.toMap()
        }
    }

    private fun accepts(field: ProviderSetting, value: String): Boolean = when (field) {
        is ProviderSetting.Switch -> value == "true" || value == "false"
        is ProviderSetting.Selection -> value in field.options
        is ProviderSetting.PublicText -> value.length <= field.maxLength && value.none(Char::isISOControl)
        else -> false
    }

    private fun validKey(key: String) = key.matches(Regex("[A-Za-z0-9_.-]{1,64}"))
}
