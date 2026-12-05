package com.lagradost.cloudstream3.extractors.helper

/** Compatibility type. The legacy helper is unavailable in this distribution. */
@Suppress("UNUSED_PARAMETER")
object NineAnimeHelper {
    fun encodeVrf(text: String, mainKey: String): String = unavailable()
    fun decodeVrf(text: String, mainKey: String): String = unavailable()
    fun encode(text: String): String = unavailable()
    fun encrypt(input: String, key: String): String = unavailable()
    fun cipher(key: String, text: String): String = unavailable()

    private fun unavailable(): Nothing =
        throw UnsupportedOperationException("The legacy NineAnime helper is unavailable.")
}
