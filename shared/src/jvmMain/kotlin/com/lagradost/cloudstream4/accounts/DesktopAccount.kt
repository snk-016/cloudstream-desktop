package com.lagradost.cloudstream4.accounts

import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class DesktopAccount(
    private val oauth: DesktopOAuth?,
    private val store: AccountCredentialStore,
    private val now: () -> Instant = Instant::now,
    private val configurationIssue: String? = null,
) {
    @Serializable
    private class StoredGrant(val subject: String, val refresh: String, val refreshExpiry: Long?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var generation = 0L
    private var grant: OAuthGrant? = null
    private var remember = false
    private var initial = true
    private var closed = false
    private var nextRenewal = Instant.MIN
    private var deletionPending = false
    private var mayHaveSavedGrant = false

    enum class Connection(val label: String) {
        Unconfigured("OAuth client required"), SignedOut("Signed out"), Authorizing("Waiting for browser"),
        Connected("Connected"), Reauthorize("Reauthorization required"), Checking("Checking authorization"),
    }

    @Volatile var connection = if (oauth == null) Connection.Unconfigured else Connection.SignedOut
        private set
    @Volatile var renewal = configurationIssue ?: "Inactive"
        private set

    init {
        scope.launch {
            while (isActive) {
                delay(1000)
                renewIfNeeded()
            }
        }
    }

    @Synchronized fun setRemember(enabled: Boolean) {
        if (closed) return
        val first = initial
        initial = false
        if (remember == enabled) return
        remember = enabled
        if (!enabled) {
            if (mayHaveSavedGrant || deletionPending) removeStored()
        } else if (first && oauth != null) {
            try {
                mayHaveSavedGrant = true
                val raw = store.read()
                if (raw == null) {
                    mayHaveSavedGrant = false
                    return
                }
                val stored = Json.decodeFromString<StoredGrant>(raw)
                grant = OAuthGrant(stored.subject, stored.refresh, Instant.MIN, stored.refreshExpiry?.let(Instant::ofEpochSecond))
                connection = Connection.Checking
                nextRenewal = Instant.MIN
                renewIfNeeded()
            } catch (_: Exception) {
                renewal = "Secure storage unavailable"
            }
        } else {
            grant?.let(::persist)
        }
    }

    @Synchronized fun signIn(reauthorize: Boolean) {
        if (closed) return
        val client = oauth ?: return
        if (job?.isActive == true || (!reauthorize && grant != null)) return
        val attempt = ++generation
        connection = Connection.Authorizing
        renewal = "Waiting"
        job = scope.launch {
            try {
                val result = runInterruptible { client.authorize(reauthorize) }
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) accept(result, "Authorization active")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (failure: Exception) {
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) {
                        connection = if (grant?.expiresAt?.let { it > now() } == true) Connection.Connected else Connection.Reauthorize
                        renewal = when (failure) {
                            is OAuthAuthorizationFailure -> failure.status
                            else -> "Authorization did not complete"
                        }
                    }
                }
            }
        }
    }

    @Synchronized private fun renewIfNeeded() {
        val client = oauth ?: return
        val current = grant ?: return
        val at = now()
        val remaining = java.time.Duration.between(at, current.expiresAt).seconds
        if (current.expiresAt <= at && connection == Connection.Connected) {
            connection = if (current.refresh != null) Connection.Checking else Connection.Reauthorize
        }
        if (closed || job?.isActive == true || at < nextRenewal || remaining > 10) return
        val token = current.refresh
        if (token == null) {
            if (remaining <= 0) {
                connection = Connection.Reauthorize
                renewal = "Authorization expired"
            }
            return
        }
        val attempt = generation
        if (remaining <= 0) connection = Connection.Checking
        renewal = "Renewing authorization"
        job = scope.launch {
            try {
                val result = runInterruptible { client.refresh(current.subject, token, current.refreshExpiresAt) }
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) accept(result, "Authorization renewed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: OAuthReauthorizationRequired) {
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) {
                        grant = null
                        connection = Connection.Reauthorize
                        renewal = "Authorization expired or revoked"
                        if (remember) removeStored()
                    }
                }
            } catch (_: Exception) {
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) {
                        connection = if (current.expiresAt > now()) Connection.Connected else Connection.Checking
                        renewal = "Renewal unavailable"
                        nextRenewal = now().plusSeconds(30)
                    }
                }
            }
        }
    }

    private fun accept(result: OAuthGrant, status: String) {
        grant = result
        connection = Connection.Connected
        renewal = status
        // Very short-lived grants should never spin a refresh loop.
        nextRenewal = now().plusSeconds(2)
        if (remember && !deletionPending) persist(result)
        if (deletionPending) renewal = "Local removal unverified. Session only."
    }

    private fun persist(current: OAuthGrant) {
        val token = current.refresh
        if (token == null) {
            if (mayHaveSavedGrant) removeStored()
            if (!deletionPending) renewal = "No persistent authorization was issued"
            return
        }
        try {
            store.write(Json.encodeToString(StoredGrant(current.subject, token, current.refreshExpiresAt?.epochSecond)))
            mayHaveSavedGrant = true
        } catch (_: Exception) {
            if (mayHaveSavedGrant) removeStored()
            if (!deletionPending) renewal = "Secure storage unavailable. Session only."
        }
    }

    @Synchronized fun signOut(revoke: Boolean) {
        if (closed || renewal == "Revoking authorization") return
        val attempt = ++generation
        job?.cancel()
        val token = grant?.let { it.refresh ?: it.access }
        grant = null
        connection = if (oauth == null) Connection.Unconfigured else Connection.SignedOut
        renewal = configurationIssue ?: "Inactive"
        if (mayHaveSavedGrant || deletionPending) removeStored()
        if (revoke && token != null && oauth != null) {
            renewal = "Revoking authorization"
            job = scope.launch {
                val success = try {
                    runInterruptible { oauth.revoke(token) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                synchronized(this@DesktopAccount) {
                    if (attempt == generation) renewal = when {
                        deletionPending -> "Local removal failed"
                        success -> "Authorization revoked"
                        else -> "Remote revocation failed. Review Google Account permissions."
                    }
                }
            }
        }
    }

    private fun removeStored() {
        try {
            store.clear()
            deletionPending = false
            mayHaveSavedGrant = false
        } catch (_: Exception) {
            deletionPending = true
            renewal = "Secure storage unavailable. Local removal unverified."
        }
    }

    @Synchronized fun close() {
        closed = true
        generation++
        grant = null
        scope.cancel()
    }
}
