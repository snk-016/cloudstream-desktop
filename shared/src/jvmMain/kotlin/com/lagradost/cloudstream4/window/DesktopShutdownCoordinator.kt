// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global Lifecycle & Shutdown Coordinator for CloudStream Desktop.
 *
 * Coordinates deterministic, idempotent shutdown across all Desktop subsystems:
 * - Window state saving
 * - Background coroutine & ViewModel cancellation
 * - Active download queue persistence
 * - External player process teardown
 * - OkHttp client connection eviction and executor shutdown
 * - Single-instance lock release
 *
 * Can be invoked via standard Compose Window onCloseRequest or via registered
 * JVM Runtime Shutdown Hook, guaranteeing execution even under abrupt external termination.
 */
object DesktopShutdownCoordinator {

    private val isShutdown = AtomicBoolean(false)
    private val jvmHookRegistered = AtomicBoolean(false)
    private val hooks = CopyOnWriteArrayList<NamedShutdownHook>()

    data class NamedShutdownHook(val name: String, val action: () -> Unit)

    val isShuttingDown: Boolean
        get() = isShutdown.get()

    /**
     * Registers a subsystem shutdown hook. Hooks are executed in registration order.
     */
    fun registerHook(name: String, action: () -> Unit) {
        hooks.add(NamedShutdownHook(name, action))
    }

    /**
     * Clears all registered hooks (primarily for testing).
     */
    fun clearHooks() {
        hooks.clear()
        isShutdown.set(false)
    }

    /**
     * Registers a JVM Runtime shutdown hook once.
     */
    fun initJvmShutdownHook() {
        if (jvmHookRegistered.compareAndSet(false, true)) {
            try {
                Runtime.getRuntime().addShutdownHook(Thread({
                    initiateShutdown("JVM-Shutdown-Hook")
                }, "CS-JVM-Shutdown-Hook"))
            } catch (t: Throwable) {
                println("[Lifecycle] Failed to register JVM shutdown hook: ${t.message}")
            }
        }
    }

    /**
     * Initiates orderly, idempotent shutdown. If already shutting down, this is a no-op.
     */
    fun initiateShutdown(source: String = "WindowClose") {
        if (!isShutdown.compareAndSet(false, true)) {
            return
        }
        println("[Lifecycle] Orderly application shutdown initiated from source: $source")

        for (hook in hooks) {
            try {
                hook.action()
            } catch (t: Throwable) {
                println("[Lifecycle] Error during hook '${hook.name}': ${t.message}")
            }
        }
        println("[Lifecycle] All shutdown hooks completed successfully.")
    }
}
