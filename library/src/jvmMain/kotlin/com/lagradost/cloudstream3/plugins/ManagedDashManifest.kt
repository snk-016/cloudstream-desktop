package com.lagradost.cloudstream3.plugins

import java.time.Duration
import java.util.UUID

/**
 * Turns a provider-generated static DASH manifest into a single-use Desktop playback ticket.
 * A ticket opens no listener, must not be persisted, and is valid for at most five minutes.
 */
object ManagedDashManifest {
    private const val prefix = "http://127.0.0.1:0/cloudstream-dash/"
    private const val capacity = 128
    private val lifetime = Duration.ofMinutes(5).toNanos()
    private class Pending(val xml: String, val deadline: Long)
    private val tickets = linkedMapOf<String, Pending>()

    @Synchronized
    fun register(xml: String): String {
        require(xml.isNotBlank() && xml.toByteArray(Charsets.UTF_8).size <= 256 * 1024)
        val now = System.nanoTime()
        tickets.entries.removeIf { now - it.value.deadline >= 0 }
        if (tickets.size >= capacity) tickets.remove(tickets.keys.first())
        val ticket = "$prefix${UUID.randomUUID()}.mpd"
        tickets[ticket] = Pending(xml, now + lifetime)
        return ticket
    }

    fun isTicket(url: String): Boolean = url.startsWith(prefix)

    @Synchronized
    fun take(url: String): String? {
        val pending = tickets.remove(url) ?: return null
        return pending.xml.takeIf { System.nanoTime() - pending.deadline < 0 }
    }

    @Synchronized
    fun discard(url: String) {
        tickets.remove(url)
    }

    @Synchronized
    fun discardPending() {
        tickets.clear()
    }
}
