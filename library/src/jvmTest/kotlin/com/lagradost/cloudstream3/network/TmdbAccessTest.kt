// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream3.network

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.*

class TmdbAccessTest {
    private class Memory : TmdbStore {
        var value: String? = null
        var writable = true
        override fun read() = value
        override fun write(value: String): Boolean {
            if (writable) this.value = value
            return writable
        }
        override fun remove(): Boolean {
            if (writable) value = null
            return writable
        }
    }

    @Test fun responseClassification() {
        fun outcome(code: Int): TmdbResult {
            val transport = OkHttpClient.Builder().addInterceptor { chain ->
                val r = chain.request()
                check(r.url.isHttps && r.url.host == "api.themoviedb.org" &&
                    r.url.encodedPath == "/3/authentication" && r.url.queryParameter("api_key") == "synthetic")
                when (code) {
                    -1 -> throw UnknownHostException("synthetic")
                    -2 -> throw SocketTimeoutException("synthetic")
                }
                Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("synthetic")
                    .body("""{"success":true}""".toResponseBody()).build()
            }.build()
            return validateTmdb("synthetic", transport)
        }
        for ((code, expected) in mapOf(200 to TmdbResult.VALID, 401 to TmdbResult.INVALID,
            403 to TmdbResult.INVALID, 429 to TmdbResult.LIMITED, -1 to TmdbResult.OFFLINE,
            -2 to TmdbResult.TIMEOUT, 503 to TmdbResult.UNAVAILABLE)) assertEquals(expected, outcome(code))
    }

    @Test fun restoreReplaceRemove() = runBlocking {
        val vault = Memory()
        var seen = ""
        fun connection() = TmdbAccess(vault, { "environment" }) {
            seen = it
            if (it == "invalid") TmdbResult.INVALID else TmdbResult.VALID
        }
        val first = connection()
        first.restore()
        assertEquals(TmdbSource.ENVIRONMENT, first.source.value)
        first.check("preview", false)
        assertNull(vault.value)
        first.check("original", true)
        val next = connection()
        next.restore()
        assertEquals(TmdbSource.SECURE, next.source.value)
        assertEquals(TmdbResult.INVALID, next.check("invalid", true))
        next.check("", false)
        assertTrue(seen == "original" && vault.value == seen)
        next.check("replacement", true)
        assertTrue(vault.value == "replacement")
        vault.writable = false
        assertEquals(TmdbResult.STORAGE_ERROR, next.remove())
        vault.writable = true
        next.remove()
        next.check("", false)
        assertTrue(seen == "environment" && vault.value == null)
    }

    @Test fun noStorageOrNetwork() = runBlocking {
        val vault = Memory().apply { writable = false }
        val access = TmdbAccess(vault, { null }) {
            if (it == "offline") throw IllegalStateException(it)
            TmdbResult.VALID
        }
        access.restore()
        assertEquals(TmdbSource.NONE, access.source.value)
        access.check("temporary", true)
        assertEquals(TmdbSource.SESSION, access.source.value)
        assertEquals(TmdbResult.UNAVAILABLE, access.check("offline", true))
        assertEquals(TmdbSource.SESSION, access.source.value)
        assertNull(vault.value)
        access.remove()
        assertEquals(TmdbSource.NONE, access.source.value)
    }
}
