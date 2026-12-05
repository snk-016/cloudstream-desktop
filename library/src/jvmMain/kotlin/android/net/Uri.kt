package android.net

import java.net.URI

open class Uri private constructor(private val uriString: String) {
    companion object {
        @JvmStatic
        fun parse(uriString: String?): Uri = Uri(uriString.orEmpty())
    }

    val host: String? get() = try { URI(uriString).host } catch (_: Throwable) { null }
    val path: String? get() = try { URI(uriString).path } catch (_: Throwable) { null }
    val scheme: String? get() = try { URI(uriString).scheme } catch (_: Throwable) { null }
    val query: String? get() = try { URI(uriString).query } catch (_: Throwable) { null }

    fun getQueryParameter(key: String): String? {
        return try {
            URI(uriString).query?.split("&")?.map { it.split("=") }?.firstOrNull { it.getOrNull(0) == key }?.getOrNull(1)
        } catch (_: Throwable) { null }
    }

    override fun toString(): String = uriString
}
