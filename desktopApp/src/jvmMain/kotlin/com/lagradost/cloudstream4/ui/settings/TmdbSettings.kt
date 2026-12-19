// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION_ERROR")
package com.lagradost.cloudstream4.ui.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.network.*
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.theme.CsColors
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TmdbCredits() {
    val density = LocalDensity.current
    val logo = remember(density) {
        requireNotNull(TmdbAccess::class.java.getResourceAsStream("/tmdb.svg")).use { loadSvgPainter(it, density) }
    }
    Image(logo, "TMDB", modifier = Modifier.width(123.dp).height(16.dp))
    Text("This product uses the TMDB API but is not endorsed or certified by TMDB.",
        color = CsColors.textColor, fontSize = 13.sp)
}

@Composable
internal fun TmdbSettings(access: TmdbAccess) {
    val source by access.source.collectAsState()
    val scope = rememberCoroutineScope()
    // Never seed the editor from the stored credential or save its contents in navigation state.
    val input = remember { TextFieldState() }
    var reveal by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val configured = source != TmdbSource.NONE && source != TmdbSource.LOADING
    val local = source == TmdbSource.SECURE || source == TmdbSource.SESSION
    val ready = !busy && source != TmdbSource.LOADING
    val editing = input.text.isNotBlank()
    val status = when (source) {
        TmdbSource.LOADING -> "Checking secure storage…"
        TmdbSource.NONE -> "Not configured. Add your own TMDB v3 API key to enable discovery."
        TmdbSource.ENVIRONMENT -> "Active via CLOUDSTREAM_TMDB_API_KEY. A saved key takes priority."
        TmdbSource.SECURE -> "Active · Key saved securely for this user"
        TmdbSource.SESSION -> "Secure storage unavailable. This key works only until you close CloudStream."
    }
    fun run(save: Boolean = false, remove: Boolean = false) {
        if (!ready) return
        reveal = false
        removing = false
        busy = true
        feedback = if (remove) "Removing key…" else "Testing connection…"
        scope.launch {
            try {
                val result = if (remove) access.remove() else access.check(input.text.toString(), save)
                feedback = when (result) {
                    TmdbResult.VALID -> when {
                        save && access.source.value == TmdbSource.SECURE -> "Connected. Key saved."
                        save -> "Connected for this session only."
                        editing -> "Connection successful. Select Save to apply this key."
                        else -> "Connection successful."
                    }
                    TmdbResult.INVALID -> "Invalid API key. Check your TMDB v3 key."
                    TmdbResult.TIMEOUT -> "Connection timed out. Try again."
                    TmdbResult.OFFLINE -> "Cannot reach TMDB. Check your internet connection."
                    TmdbResult.LIMITED -> "TMDB rate limit reached. Try again later."
                    TmdbResult.UNAVAILABLE -> "TMDB could not validate the key. Try again later."
                    TmdbResult.STORAGE_ERROR -> "Cannot remove the saved key. Unlock secure storage and retry."
                    TmdbResult.REMOVED -> "Local key removed."
                }
                if (result == TmdbResult.REMOVED || (result == TmdbResult.VALID && save)) input.clearText()
            } finally {
                busy = false
            }
        }
    }
    Text(status, color = if (source == TmdbSource.SESSION) Color(0xffffc366) else CsColors.textColor)
    Text(if (local) "New API key · leave blank to test the current key" else "API key (v3) · type or paste",
        color = CsColors.textColor, fontSize = 14.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        BasicSecureTextField(
            state = input, enabled = ready,
            textObfuscationMode = if (reveal) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
            cursorBrush = SolidColor(Color.White),
            modifier = Modifier.weight(1f).semantics { contentDescription = "TMDB API key" }
                .onFocusChanged { focused = it.isFocused }
                .background(Color.Black, RoundedCornerShape(8.dp))
                .border(1.dp, if (focused) Color.White else CsColors.whiteAttr40, RoundedCornerShape(8.dp))
                .padding(14.dp)
        )
        TvButton(if (reveal) "Hide" else "Show", { reveal = !reveal }, enabled = ready && editing, modifier = Modifier.alpha(if (ready && editing) 1f else 0.5f))
    }
    if (feedback.isNotEmpty()) Text(feedback, color = CsColors.textColor, fontSize = 14.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TvButton("Test Connection", { run() }, enabled = ready && (configured || editing),
            modifier = Modifier.alpha(if (ready && (configured || editing)) 1f else 0.5f))
        TvButton("Save", { run(save = true) }, enabled = ready && editing, isPrimary = true,
            modifier = Modifier.alpha(if (ready && editing) 1f else 0.5f))
        if (local) TvButton("Remove Key", { removing = true }, enabled = ready)
        TvButton("Get API Key", {
            scope.launch {
                val opened = withContext(Dispatchers.IO) {
                    runCatching { Desktop.getDesktop().browse(URI("https://www.themoviedb.org/settings/api")) }.isSuccess
                }
                if (!opened) feedback = "Open https://www.themoviedb.org/settings/api in your browser."
            }
        }, enabled = ready)
    }
    if (removing) {
        Text("Remove the local key? An environment key will take over if present.", color = CsColors.textColor)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvButton("Cancel", { removing = false })
            TvButton("Confirm Removal", { run(remove = true) })
        }
    }
    TmdbCredits()
}
