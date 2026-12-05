package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.plugins.ProviderSetting
import com.lagradost.cloudstream3.plugins.ProviderSettings
import com.lagradost.cloudstream3.plugins.ProviderSettingsSchema
import com.lagradost.cloudstream3.plugins.ProviderSettingsSection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopProviderSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private class Fixture(private val schemaVersion: Int = 1) : ProviderSettings {
        var applied = emptyMap<String, String>()
        private var actions = 0

        override fun describeSettings() = ProviderSettingsSchema(schemaVersion, listOf(
            ProviderSettingsSection("general", "Preferences", null, listOf(
                ProviderSetting.Switch("wide", "Wide", false),
                ProviderSetting.Selection("layout", "Layout", mapOf("grid" to "Grid", "list" to "List"), "grid"),
                ProviderSetting.PublicText("label", "Label", "Default", 16),
                ProviderSetting.Status("count", "Count"),
                ProviderSetting.Action("increment", "Increment"),
            )),
        ))

        override fun applySettings(section: String, values: Map<String, String>) { applied = values }
        override fun performSettingsAction(section: String, action: String, values: Map<String, String>) {
            assertEquals(applied, values)
            actions++
        }
        override fun settingsStatus(section: String, key: String) = actions.toString()
    }

    @Test fun persistsOnlyEditableValuesPerProviderAndRestoresThemOnActivation() {
        val settings = DesktopProviderSettings(folder.root) { file, data -> file.writeText(data) }
        val first = Fixture()
        val panel = settings.attach(first, "first")!!
        val second = Fixture()
        val other = settings.attach(second, "second")!!
        val choices = mapOf("wide" to "true", "layout" to "list", "label" to "Fixture")
        settings.save(panel, mapOf("general" to choices))
        settings.action(panel, "general", "increment")
        assertEquals("1", settings.snapshot(panel).statuses.getValue("general")["count"])
        assertEquals("0", settings.snapshot(other).statuses.getValue("general")["count"])
        assertEquals("false", second.applied["wide"])
        val restart = Fixture()
        settings.attach(restart, "first")
        assertEquals(choices, restart.applied)
        assertFalse(panel.file.readText().contains("increment"))
        assertFalse(panel.file.readText().contains("count"))
    }

    @Test fun rejectsUnsupportedSchemaUnknownActionsAndInvalidWrites() {
        val settings = DesktopProviderSettings(folder.root) { file, data -> file.writeText(data) }
        assertNull(settings.attach(Fixture(2), "unsupported"))
        val panel = settings.attach(Fixture(), "supported")!!
        for ((key, value) in listOf("count" to "4", "layout" to "unknown", "label" to "a\nb", "wide" to "TRUE")) {
            assertThrows(IllegalArgumentException::class.java) {
                settings.save(panel, mapOf("general" to mapOf(key to value)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { settings.action(panel, "general", "count") }
        assertFalse(panel.file.exists())
    }

    @Test fun failedWriteRestoresAppliedValues() {
        val settings = DesktopProviderSettings(folder.root) { _, _ -> error("Fixture write failed") }
        val fixture = Fixture()
        val panel = settings.attach(fixture, "first")!!
        assertThrows(IllegalStateException::class.java) {
            settings.save(panel, mapOf("general" to mapOf("wide" to "true")))
        }
        assertEquals("false", fixture.applied["wide"])
    }
}
