package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.plugins.ManagedDashManifest
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DashManifestSessionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun ticketsAreSingleUseAndBounded() {
        val first = ManagedDashManifest.register("<MPD/>")
        val second = ManagedDashManifest.register("<MPD id='new'/>")
        assertEquals("<MPD/>", ManagedDashManifest.take(first))
        assertNull(ManagedDashManifest.take(first))
        assertNull(ManagedDashManifest.take("$second?replay"))
        assertEquals("<MPD id='new'/>", ManagedDashManifest.take(second))
        val evicted = ManagedDashManifest.register("<MPD/>")
        val recent = List(128) { ManagedDashManifest.register("<MPD/>") }
        try {
            assertNull(ManagedDashManifest.take(evicted))
            assertNotNull(ManagedDashManifest.take(recent.last()))
        } finally {
            recent.forEach(ManagedDashManifest::discard)
        }
    }

    @Test fun manifestLifetimeAndListenerTeardownAreBounded() {
        DashManifestSession("<MPD/>", Duration.ofMillis(750)).use { active ->
            assertEquals(200, status(active.url))
            assertEquals(200, status(active.url, "HEAD"))
            assertEquals(405, status(active.url, "POST"))
            assertEquals(404, status(active.url + "?replay"))
            awaitClosed(active.url)
        }
    }

    @Test fun closeRejectsOldRouteWithoutTouchingSiblingSession() {
        DashManifestSession("<MPD id='old'/>").use { old ->
            DashManifestSession("<MPD id='new'/>").use { replacement ->
                val oldRouteOnReplacement = "http://127.0.0.1:${URI(replacement.url).port}${URI(old.url).path}"
                assertEquals(404, status(oldRouteOnReplacement))
                old.close()
                awaitClosed(old.url)
                assertEquals(200, status(replacement.url))
            }
        }
    }

    @Test fun cancellationDuringPlayerPreparationClosesAllocatedListener() = runBlocking {
        val manager = ExternalPlayerManager(JsonPreferenceStore(temporary.root.resolve("settings.json")))
        val type = if (System.getProperty("os.name").startsWith("Windows")) ExternalPlayerType.MPV_NET
            else ExternalPlayerType.MPV_ORIGINAL
        manager.updateConfig(ExternalPlayerConfig(playerType = type))
        val prepared = CompletableDeferred<String>()
        val resume = CountDownLatch(1)
        manager.openDashManifest = { xml ->
            DashManifestSession(xml).also {
                prepared.complete(it.url)
                resume.await(5, TimeUnit.SECONDS)
            }
        }
        try {
            assumeNotNull(manager.detectExecutable(type))
            val ticket = ManagedDashManifest.register("<MPD/>")
            val job = launch { manager.launch(MediaItem(ticket)) }
            try {
                val url = withTimeout(3000) { prepared.await() }
                assertEquals(200, status(url))
                job.cancel()
                resume.countDown()
                job.cancelAndJoin()
                awaitClosed(url)
                assertNull(manager.currentProcess)
                assertNull(ManagedDashManifest.take(ticket))
            } finally {
                resume.countDown()
                job.cancelAndJoin()
            }
        } finally {
            manager.close()
        }
    }

    private fun status(url: String, method: String = "GET"): Int {
        val connection = URI(url).toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        connection.connectTimeout = 300
        connection.readTimeout = 300
        connection.requestMethod = method
        return try {
            connection.responseCode
        } catch (_: java.io.IOException) {
            -1
        } finally {
            connection.disconnect()
        }
    }

    private fun awaitClosed(url: String) {
        val limit = System.nanoTime() + Duration.ofSeconds(3).toNanos()
        while (status(url) != -1 && System.nanoTime() < limit) Thread.sleep(20)
        assertEquals(-1, status(url))
    }
}
