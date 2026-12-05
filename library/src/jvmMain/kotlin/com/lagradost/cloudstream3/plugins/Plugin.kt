package com.lagradost.cloudstream3.plugins

import android.content.Context

/**
 * JVM compatibility base class for [com.lagradost.cloudstream3.plugins.Plugin].
 *
 * Extends [BasePlugin] so community CloudStream providers overriding
 * [load(context: Context)] execute cleanly when loaded via [DesktopPluginLoader].
 */
abstract class Plugin : BasePlugin() {
    /**
     * Called when your Plugin is loaded on Android.
     * @param context Context
     */
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    /**
     * Called when your Plugin is loaded on Desktop JVM.
     * Delegates to [load(Context)] so Android-style plugins execute their registration logic.
     */
    override fun load() {
        load(Context())
    }

    /**
     * Optional settings callback for Android plugins (no-op on Desktop JVM).
     */
    var openSettings: ((context: Context) -> Unit)? = null
}
