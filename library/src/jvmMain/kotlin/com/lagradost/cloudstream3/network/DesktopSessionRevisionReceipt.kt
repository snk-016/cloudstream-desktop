package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import android.webkit.CookieManager.CookieEntry
import com.lagradost.cloudstream3.InternalAPI
import okhttp3.HttpUrl
import okhttp3.Request
import java.net.ProtocolException

@InternalAPI
class SupersededDesktopSessionException : ProtocolException("Desktop session changed during extraction")

/** Tracks selected cookie revisions across a single watch response. The receipt contains no values. */
@InternalAPI
class DesktopSessionRevisionReceipt(private val watch: HttpUrl, cookieNames: Set<String>) {
    private val names = cookieNames.toSet()

    private data class Completed(
        val sent: Map<CookieEntry, Long>,
        val beforeRenewal: Map<CookieEntry, Long>,
        val afterRenewal: Map<CookieEntry, Long>,
        val rejectedRenewals: List<CookieEntry>
    )

    @Volatile
    private var completed: Completed? = null

    fun captureOnWatch(builder: Request.Builder): Request.Builder =
        builder.tag(DesktopSessionRevisionReceipt::class.java, this)

    fun requireOnRequest(builder: Request.Builder, target: HttpUrl): Request.Builder {
        val jar = CookieManager.getInstance()
        jar.transaction { requireCurrent(jar, target, System.currentTimeMillis()) }
        return builder.tag(RequiredDesktopSessionRevision::class.java, RequiredDesktopSessionRevision(this))
    }

    internal fun snapshot(jar: CookieManager, now: Long) = jar.scopedCookieRevisions(watch.host, names, now)

    internal fun complete(
        jar: CookieManager,
        url: HttpUrl,
        sent: Map<CookieEntry, Long>,
        revision: Long,
        renewals: List<CookieEntry>,
        applyRenewal: () -> Unit
    ) {
        check(url == watch)
        val now = System.currentTimeMillis()
        val before = snapshot(jar, now)
        applyRenewal()
        val rejected = renewals.filter { it.name in names && jar.cookieRevision(it.key) != revision }
            .map { it.copy(value = "") }
        completed = Completed(sent, before, snapshot(jar, now), rejected)
    }

    internal fun requireCurrent(jar: CookieManager, target: HttpUrl, now: Long) {
        val receipt = completed ?: throw SupersededDesktopSessionException()
        if (target.scheme != watch.scheme || target.host != watch.host || target.port != watch.port) {
            throw SupersededDesktopSessionException()
        }
        val watchUrl = watch.toString()
        val targetUrl = target.toString()
        fun relevant(entry: CookieEntry) =
            jar.matchesCookieScope(watchUrl, entry) || jar.matchesCookieScope(targetUrl, entry)
        if (receipt.sent.filterKeys(::relevant) != receipt.beforeRenewal.filterKeys(::relevant) ||
            receipt.rejectedRenewals.any(::relevant) ||
            receipt.afterRenewal.filterKeys(::relevant) != snapshot(jar, now).filterKeys(::relevant)
        ) throw SupersededDesktopSessionException()
    }
}

internal class RequiredDesktopSessionRevision(val receipt: DesktopSessionRevisionReceipt)
