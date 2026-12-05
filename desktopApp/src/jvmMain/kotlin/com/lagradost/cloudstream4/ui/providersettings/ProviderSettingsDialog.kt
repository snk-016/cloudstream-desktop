package com.lagradost.cloudstream4.ui.providersettings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.plugins.ProviderSetting
import com.lagradost.cloudstream3.plugins.ProviderSettingsSection
import com.lagradost.cloudstream4.plugins.DesktopProviderSettings
import com.lagradost.cloudstream4.plugins.DesktopRepositoryManager
import com.lagradost.cloudstream4.plugins.PluginEventManager
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val LocalProviderSettingsChanges = compositionLocalOf<State<Long>> { error("Missing provider settings lifecycle") }
val LocalProviderSettingsRepository = compositionLocalOf<DesktopRepositoryManager?> { null }

@Composable
fun rememberProviderSettingsChanges(): State<Long> {
    val revision = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val signals = Channel<Unit>(Channel.CONFLATED)
        val listener: () -> Unit = { signals.trySend(Unit) }
        PluginEventManager.addListener(listener)
        try {
            revision.longValue++
            for (signal in signals) revision.longValue++
        } finally {
            PluginEventManager.removeListener(listener)
            signals.close()
        }
    }
    return revision
}

@Composable
fun ProviderSettingsButton(path: String?, title: String, providerName: String? = null) {
    val repository = LocalProviderSettingsRepository.current ?: return
    // A replacement removes the old panel and dismisses its dialog.
    LocalProviderSettingsChanges.current.value
    val location = path ?: return
    val panel = repository.settingsPanel(location) ?: return
    val sections = remember(panel, providerName) {
        panel.sections.filter { providerName == null || it.providerName == null || it.providerName == providerName }
    }
    if (sections.isEmpty()) return
    var open by remember(panel) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    IconButton(
        onClick = { open = true },
        modifier = Modifier.size(34.dp).focusRequester(focus).semantics { contentDescription = "Settings for $title" },
    ) {
        TvIcons.Tune(size = 18.dp)
    }
    if (open) {
        SettingsDialog(repository, location, title, panel, sections) {
            open = false
            focus.requestFocus()
        }
    }
}

@Composable
private fun SettingsDialog(
    repository: DesktopRepositoryManager,
    location: String,
    title: String,
    panel: DesktopProviderSettings.Panel,
    sections: List<ProviderSettingsSection>,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<DesktopProviderSettings.State?>(null) }
    var draft by remember { mutableStateOf(emptyMap<String, Map<String, String>>()) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }

    suspend fun refresh() {
        val current = repository.readSettings(location, panel)
        if (current == null) close() else {
            snapshot = current
            draft = current.values
        }
    }

    suspend fun operation(block: suspend () -> Unit) {
        busy = true
        error = false
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        } catch (_: LinkageError) {
            error = true
        } finally {
            busy = false
        }
    }

    LaunchedEffect(panel) {
        operation { refresh() }
        if (panel.hasLiveStatus) while (true) {
            delay(750)
            val existing = snapshot ?: continue
            if (!busy) {
                val current = repository.readSettings(location, panel)
                if (current == null) {
                    close()
                    break
                }
                if (!busy && snapshot === existing) snapshot = current
            }
        }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text("$title Settings") },
        containerColor = CsColors.boxItemBackground,
        shape = CsDimens.shape,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (error) Text("Provider settings could not complete the operation.", color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                val current = snapshot
                if (current != null) for (section in sections) {
                    Text(section.title, style = MaterialTheme.typography.titleMedium)
                    val values = draft.getValue(section.key)
                    for (field in section.fields) {
                        val value = values[field.key]
                        val update: (String) -> Unit = { draft = draft + (section.key to (values + (field.key to it))) }
                        when (field) {
                            is ProviderSetting.Switch -> Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(field.label, Modifier.weight(1f))
                                Switch(
                                    checked = value == "true",
                                    onCheckedChange = { update(it.toString()) },
                                    enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = field.label },
                                )
                            }
                            is ProviderSetting.Selection -> SelectionField(field, value.orEmpty(), !busy, update)
                            is ProviderSetting.PublicText -> OutlinedTextField(
                                value = value.orEmpty(),
                                onValueChange = { if (it.length <= field.maxLength && it.none(Char::isISOControl)) update(it) },
                                label = { Text(field.label) },
                                enabled = !busy,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            is ProviderSetting.Status -> Text("${field.label} · ${current.statuses[section.key]?.get(field.key).orEmpty()}")
                            is ProviderSetting.Action -> OutlinedButton(
                                enabled = !busy && draft == current.values,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        operation {
                                            if (repository.runSettingsAction(location, panel, section.key, field.key)) refresh()
                                            else close()
                                        }
                                    }
                                },
                            ) { Text(field.label) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && snapshot != null && draft != snapshot?.values,
                onClick = {
                    busy = true
                    scope.launch {
                        operation {
                            if (repository.saveSettings(location, panel, draft)) refresh() else close()
                        }
                    }
                },
            ) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun SelectionField(field: ProviderSetting.Selection, value: String, enabled: Boolean, update: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
            Text("${field.label} · ${field.options[value].orEmpty()}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            field.options.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { update(key); expanded = false })
            }
        }
    }
}
