package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.state.ActionHandler
import com.lagradost.cloudstream4.state.DefaultStateContainer
import com.lagradost.cloudstream4.state.SingleActiveQuery
import com.lagradost.cloudstream4.state.StateContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Immutable
data class GithubState(
    val dialog: GithubDialog? = null,
)

@Immutable
sealed class GithubUpdateDialogState {
    data class Error(val error: Throwable) : GithubUpdateDialogState()
    data class DownloadProgress(val progress: Long, val total: Long?) : GithubUpdateDialogState()
    object Loading : GithubUpdateDialogState()
    object NoUpdateFound : GithubUpdateDialogState()
    data class UpdateFound(
        val file: GithubFile,
        val newSha: String?,
        val oldSha: String?,
    ) : GithubUpdateDialogState()
}

@Immutable
data class GithubDialog(
    val isPrerelease: Boolean,
    val isFromUser: Boolean,
    val state: GithubUpdateDialogState,
)

/** GitHub file update package */
@Immutable
data class GithubFile(
    /** File digest, sha:xxx */
    val digest: String?,
    /** File url for download */
    val downloadUrl: String,
    /** Filename without the extension */
    val displayName: String,
    /** Changelog, aka the commit message */
    val changeLog: String,
    /** Name of the tag, aka unique release name like vX.X.X or pre-release */
    val tagName: String,
    /** Unique node id */
    val nodeId: String,
)

@Immutable
sealed class GithubAction {
    object AutoSearchForUpdate : GithubAction()
    object SearchForUpdate : GithubAction()
    object Dismiss : GithubAction()
    data class SkipThisUpdate(val file: GithubFile) : GithubAction()
    data class Update(val file: GithubFile) : GithubAction()
    data class SkipUpdate(val file: GithubFile) : GithubAction()
}

interface AppUpdater {
    @Throws
    suspend fun update(
        settings: AppSettings,
        url: String,
        digest: DigestPair?,
        downloadProgress: (Long, Long?) -> Unit,
    )
}

interface GithubRepository {
    @Throws
    suspend fun getRelease(
        userName: String,
        repository: String,
        prerelease: Boolean,
        prereleaseTag: String,
        contentType: String,
    ): GithubFile

    @Throws
    suspend fun getSha(
        userName: String,
        repository: String,
        tag: String,
    ): String
}

/** The digest pair to verify that a file is correctly downloaded */
data class DigestPair(
    val algorithm: String,
    val digest: ByteArray,
) {
    companion object {
        /**
         * Parses a digest string in either prefixed format (e.g. "sha256:HEX", "sha256-HEX", "sha-256:HEX")
         * or bare 64-character hexadecimal SHA-256 string.
         * Returns null if digest is null, blank, unsupported algorithm, or malformed.
         */
        fun parse(digestPair: String?): DigestPair? {
            if (digestPair == null) return null
            val trimmed = digestPair.trim()
            if (trimmed.isEmpty()) return null

            // 1. Support bare 64-character hexadecimal SHA-256 hashes
            if (trimmed.length == 64 && trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                val bytes = safe { trimmed.hexToByteArray() } ?: return null
                if (bytes.size != 32) return null
                return DigestPair("sha256", bytes)
            }

            // 2. Parse prefixed formats (e.g. "sha256:...", "sha256-...", "sha-256:...", "sha-256-...")
            val (rawAlgorithm, hexString) = when {
                trimmed.contains(":") -> {
                    val split = trimmed.split(":", limit = 2)
                    split[0] to split[1]
                }
                trimmed.startsWith("sha-256-", ignoreCase = true) -> {
                    "sha-256" to trimmed.substring("sha-256-".length)
                }
                trimmed.startsWith("sha-512-", ignoreCase = true) -> {
                    "sha-512" to trimmed.substring("sha-512-".length)
                }
                trimmed.startsWith("sha-1-", ignoreCase = true) -> {
                    "sha-1" to trimmed.substring("sha-1-".length)
                }
                trimmed.contains("-") -> {
                    val split = trimmed.split("-", limit = 2)
                    split[0] to split[1]
                }
                else -> return null
            }

            val algorithmClean = rawAlgorithm.trim().lowercase()
            val hexClean = hexString.trim()
            if (algorithmClean.isEmpty() || hexClean.isEmpty()) return null

            val digestAlgorithm = when (algorithmClean) {
                "sha256", "sha-256" -> "sha256"
                "sha512", "sha-512" -> "sha512"
                "sha1", "sha-1" -> "sha1"
                "md5" -> "md5"
                else -> return null
            }

            // Reject odd-length or non-hexadecimal content
            if (hexClean.length % 2 != 0 || !hexClean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return null
            }

            val digestByteArray = safe { hexClean.hexToByteArray() } ?: return null

            // Enforce exact byte lengths for cryptographic digests
            when (digestAlgorithm) {
                "sha256" -> if (digestByteArray.size != 32) return null
                "sha512" -> if (digestByteArray.size != 64) return null
                "sha1" -> if (digestByteArray.size != 20) return null
                "md5" -> if (digestByteArray.size != 16) return null
            }

            return DigestPair(digestAlgorithm, digestByteArray)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        val other = other as? DigestPair ?: return false

        if (algorithm != other.algorithm) return false
        if (!digest.contentEquals(other.digest)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = algorithm.hashCode()
        result = 31 * result + digest.contentHashCode()
        return result
    }
}

/**
 * Cross-platform downloader for updates served by GitHub.
 *
 * To allow this Cross-platform behavior work we split up the UI from the Viewmodel,
 * and the Viewmodel from the installer.
 * ```
 * UI:          Renders the current viewmodel state
 * Viewmodel:   Searches for updates on GitHub
 * AppUpdater:  Installs the update from the raw GitHub url
 *
 * UI -(onAction)-> Viewmodel -(invokes)-> AppUpdater
 *   <---(state)---/        <--(callback)--/
 * ```
 * */
class GithubViewModel(
    val remoteUserName: String,
    val remoteRepository: String,
    val remotePrereleaseTag: String,
    val remoteContentType: String,
    val versionName: String,
    val isPrerelease: Boolean,
    val isDebug: Boolean,
    val buildSha: String,
    val settings: AppSettings,
    val updater: AppUpdater,
    val repository: GithubRepository,
) : ViewModel(), StateContainer<GithubState> by DefaultStateContainer(GithubState()),
    ActionHandler<GithubAction> {
    private val updateDispatcher = SingleActiveQuery(Dispatchers.IO)

    override fun onAction(action: GithubAction) {
        when (action) {
            GithubAction.SearchForUpdate -> {
                ioSafe {
                    searchForUpdate(prerelease = isPrerelease, fromUser = true)
                }
            }

            GithubAction.Dismiss -> {
                viewModelScope.launch {
                    updateDispatcher.cancel()
                    updateState { copy(dialog = null) }
                }
            }

            is GithubAction.SkipThisUpdate -> {
                settings.updates.skipUpdate.set(action.file.nodeId)
            }

            GithubAction.AutoSearchForUpdate -> {
                if (!isDebug && settings.updates.showAppUpdates.get()) {
                    ioSafe {
                        searchForUpdate(prerelease = isPrerelease, fromUser = false)
                    }
                }
            }

            is GithubAction.SkipUpdate -> {
                settings.updates.skipUpdate.set(action.file.nodeId)
            }

            is GithubAction.Update -> {
                ioSafe {
                    installUpdate(action.file.downloadUrl, action.file.digest)
                }
            }
        }
    }

    /** Cancel the old update, and catch possible errors from the block and show as a new state */
    private suspend fun dispatchUpdate(block: /* @Throws */ suspend () -> Unit) {
        updateDispatcher.launch {
            try {
                block()
            } catch (t: Throwable) {
                // If it was canceled ignore it as we probably launched another update check
                if (!isActive) {
                    return@launch
                }
                // Otherwise we display the error
                updateState {
                    copy(dialog = dialog?.copy(state = GithubUpdateDialogState.Error(t)))
                }
            }
        }
    }

    private suspend fun installUpdate(url: String, digestPair: String?) = dispatchUpdate {
        updater.update(
            settings = settings,
            url = url,
            digest = DigestPair.parse(digestPair),
        ) { progress, total ->
            updateState {
                copy(
                    dialog = dialog?.copy(
                        state = GithubUpdateDialogState.DownloadProgress(
                            progress = progress,
                            total = total
                        )
                    )
                )
            }
        }
        updateState {
            copy(
                dialog = null
            )
        }
    }

    private suspend fun searchForUpdate(
        prerelease: Boolean,
        fromUser: Boolean,
    ) = dispatchUpdate {
        val baseDialog = GithubDialog(
            isPrerelease = prerelease,
            isFromUser = fromUser,
            state = GithubUpdateDialogState.Loading
        )

        updateState {
            copy(dialog = baseDialog)
        }

        // If on pre-release check if the sha matches, as we do not look at the version
        var oldSha: String? = null
        var newSha: String? = null
        if (prerelease) {
            val sha = repository.getSha(
                tag = remotePrereleaseTag,
                userName = remoteUserName,
                repository = remoteRepository,
            )
            oldSha = buildSha.take(7)
            newSha = sha.take(7)

            // Only match the first 7 chars, as that is what is saved
            if (oldSha == newSha) {
                updateState {
                    copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
                }
                return@dispatchUpdate
            }
        }

        val release = repository.getRelease(
            prerelease = prerelease,
            userName = remoteUserName,
            repository = remoteRepository,
            prereleaseTag = remotePrereleaseTag,
            contentType = remoteContentType
        )

        // If on stable, only check that the display name matches
        if (!prerelease && release.displayName == versionName) {
            updateState {
                copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
            }
            return@dispatchUpdate
        }

        // If this was automated, and we have pressed "skip this update" then check the node-id
        if (!fromUser && release.nodeId == settings.updates.skipUpdate.get()) {
            updateState {
                copy(dialog = baseDialog.copy(state = GithubUpdateDialogState.NoUpdateFound))
            }
            return@dispatchUpdate
        }

        updateState {
            copy(
                dialog = baseDialog.copy(
                    state = GithubUpdateDialogState.UpdateFound(
                        file = release,
                        newSha = newSha,
                        oldSha = oldSha
                    )
                )
            )
        }
    }
}