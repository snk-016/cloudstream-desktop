package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf

/**
 * Thread-safe event notifier for dynamic plugin lifecycle events (load, unload, update).
 * Allows ViewModels (SearchViewModel, HomeViewModel) to observe plugin changes
 * and synchronize their provider states without requiring an application restart.
 */
object PluginEventManager {
    private val listeners = atomicListOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyPluginsChanged() {
        val targets = listeners.withLock {
            listeners.toList()
        }
        for (listener in targets) {
            try {
                listener.invoke()
            } catch (t: Throwable) {
                println("[PluginEventManager] Error invoking plugin listener: ${t.message}")
            }
        }
    }
}
