package com.lagradost.cloudstream4.update

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.nio.file.Files

internal class UpdateController(private val scope: CoroutineScope) {
    var release by mutableStateOf<Release?>(null)
    var visible by mutableStateOf(false)
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)
    var progress by mutableStateOf<Float?>(null)
    var failed by mutableStateOf(false)
    var checked = false
        private set
    private var transfer: Transfer? = null

    fun cancel() {
        transfer?.cancel()
    }

    private fun run(action: suspend (Transfer) -> Unit) {
        if (busy) return
        val task = Transfer()
        transfer = task
        busy = true
        failed = false
        scope.launch {
            try {
                action(task)
            } catch (e: Exception) {
                failed = true
                status = when (e) {
                    is UpdateFailure -> e.message.orEmpty()
                    is java.util.concurrent.CancellationException -> "Cancelled."
                    is java.nio.file.FileSystemException -> "Cannot stage the update. Check disk space and permissions."
                    is kotlinx.serialization.SerializationException -> "Invalid release metadata."
                    else -> "Update unavailable. Check your connection, free space and permissions, then retry."
                }
            } finally {
                busy = false
                progress = null
                transfer = null
            }
        }
    }

    fun check(manual: Boolean) {
        checked = true
        if (manual) visible = true
        if (busy) return
        status = "Checking GitHub Releases…"
        release = null
        run { task ->
            release = withContext(Dispatchers.IO) { Releases().check(task) }
            status = when {
                release == null -> "You have the latest stable version."
                platform == null || System.getProperty("jpackage.app-path") == null ->
                    "Automatic replacement is unavailable for this build."
                else -> "Installation will close CloudStream and restart it when supported."
            }
            if (release != null) visible = true
        }
    }

    fun install(idle: () -> Boolean, locations: () -> List<java.io.File>, close: () -> Unit) {
        val selected = release ?: return
        val target = platform ?: return
        run { task ->
            ensure(idle(), "Stop playback and pause downloads before installing.")
            status = "Checking the signed manifest and downloading…"
            progress = 0f
            val dir = Files.createTempDirectory("cs-update-").toFile()
            var committed = false
            var helper: Process? = null
            try {
                withContext(Dispatchers.IO) {
                    checkDataLocations(if (target == Target.MSI) installedRoot(target) else portableBase(installedRoot(target)), locations())
                    Releases().download(selected, target, dir, task) { progress = it }
                    task.check()
                    status = "Preparing verified update…"
                    val pending = PendingInstall(dir, selected, target)
                    pending.prepare(task)
                    task.check()
                    val child = pending.handoff()
                    helper = child
                    withTimeoutOrNull(45000) {
                        while (child.isAlive && !dir.resolve("ready").isFile) {
                            task.check()
                            delay(150)
                        }
                    }
                    ensure(child.isAlive && dir.resolve("ready").isFile, "The update helper could not start safely.")
                }
                task.check()
                ensure(idle(), "Playback or downloads started. Stop them before installing.")
                ensure(dir.resolve("consent").createNewFile(), "Unable to confirm installation.")
                committed = true
                close()
            } finally {
                if (!committed) withContext(NonCancellable + Dispatchers.IO) {
                    helper?.destroy()
                    dir.deleteRecursively()
                }
            }
        }
    }
}

@Composable
internal fun UpdateDialog(controller: UpdateController, idle: () -> Boolean, locations: () -> List<java.io.File>, close: () -> Unit) {
    if (!controller.visible) return
    val release = controller.release
    val dismiss = { controller.visible = false }
    AlertDialog(
        onDismissRequest = { if (!controller.busy) dismiss() },
        title = { Text("Application updates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Installed  ${DesktopIdentity.version}   ·   ${DesktopIdentity.installation}")
                if (release != null) {
                    Text("Available  ${release.version}")
                    Text(release.notes.ifBlank { "No release notes provided." },
                        Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
                }
                Text(controller.status)
                val percent = controller.progress
                if (percent != null) {
                    LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth())
                    Text("${(percent * 100).toInt()}%")
                } else if (controller.busy) LinearProgressIndicator()
            }
        },
        confirmButton = {
            if (!controller.busy) {
                if (release != null && platform != null && System.getProperty("jpackage.app-path") != null) {
                    Button(onClick = { controller.install(idle, locations, close) }) {
                        Text(if (controller.failed) "Retry Download and Install" else "Download and Install")
                    }
                } else if (controller.failed) TextButton(onClick = { controller.check(true) }) { Text("Retry") }
            }
        },
        dismissButton = {
            if (controller.busy) TextButton(onClick = controller::cancel) { Text("Cancel") }
            else Button(onClick = dismiss, modifier = Modifier.sizeIn(minWidth = 100.dp, minHeight = 46.dp),
                colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xff264b78), contentColor = androidx.compose.ui.graphics.Color.White)) { Text(if (release == null) "Close" else "Later") }
        }
    )
}
