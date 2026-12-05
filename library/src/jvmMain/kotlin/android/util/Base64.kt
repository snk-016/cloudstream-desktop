package android.util

import java.nio.charset.StandardCharsets

/**
 * JVM compatibility shim for [android.util.Base64].
 *
 * Provides Android-compatible Base64 encoding and decoding for JVM desktop targets,
 * allowing CloudStream community providers written with Android APIs to compile and
 * execute on desktop JVM without runtime linkage errors or modification.
 */
class Base64 private constructor() {
    companion object {
        /** Default values for encoder/decoder flags. */
        const val DEFAULT: Int = 0

        /** Encoder flag bit to omit the padding '=' characters at the end of the output. */
        const val NO_PADDING: Int = 1

        /** Encoder flag bit to omit all line terminators (i.e., the output will be on one long line). */
        const val NO_WRAP: Int = 2

        /** Encoder flag bit to indicate lines should be terminated with CRLF instead of just LF. */
        const val CRLF: Int = 4

        /** Encoder flag bit to use the "URL and filename safe" Base64 alphabet. */
        const val URL_SAFE: Int = 8

        /** Flag passed to Base64OutputStream to indicate that upon close(), the underlying stream should not be closed. */
        const val NO_CLOSE: Int = 16

        /**
         * Decode the Base64-encoded data in [str] and return the data in a new byte array.
         *
         * The decoder is tolerant of whitespace (\r, \n, \t, ' ') and handles unpadded inputs
         * as well as standard and URL-safe alphabets.
         *
         * @throws IllegalArgumentException if the input string contains invalid Base64 characters
         *         or incomplete 1-character terminal units.
         */
        @JvmStatic
        fun decode(str: String, flags: Int): ByteArray {
            return decodeInternal(str, flags)
        }

        /**
         * Decode the Base64-encoded data in [input] and return the data in a new byte array.
         */
        @JvmStatic
        fun decode(input: ByteArray, flags: Int): ByteArray {
            return decode(input, 0, input.size, flags)
        }

        /**
         * Decode the Base64-encoded data in [input] starting at [offset] for [len] bytes.
         */
        @JvmStatic
        fun decode(input: ByteArray, offset: Int, len: Int, flags: Int): ByteArray {
            if (len == 0) return ByteArray(0)
            require(offset >= 0 && offset <= input.size) { "Bad offset: $offset, size: ${input.size}" }
            require(len >= 0 && offset + len <= input.size) { "Bad len: $len, offset: $offset, size: ${input.size}" }

            val str = String(input, offset, len, StandardCharsets.US_ASCII)
            return decodeInternal(str, flags)
        }

        /**
         * Base64-encode the given data and return a newly allocated byte array with the result.
         */
        @JvmStatic
        fun encode(input: ByteArray, flags: Int): ByteArray {
            return encode(input, 0, input.size, flags)
        }

        /**
         * Base64-encode the given data and return a newly allocated byte array with the result.
         */
        @JvmStatic
        fun encode(input: ByteArray, offset: Int, len: Int, flags: Int): ByteArray {
            return encodeToString(input, offset, len, flags).toByteArray(StandardCharsets.US_ASCII)
        }

        /**
         * Base64-encode the given data and return a newly allocated String with the result.
         */
        @JvmStatic
        fun encodeToString(input: ByteArray, flags: Int): String {
            return encodeToString(input, 0, input.size, flags)
        }

        /**
         * Base64-encode the given data starting at [offset] for [len] bytes and return a newly allocated String.
         */
        @JvmStatic
        fun encodeToString(input: ByteArray, offset: Int, len: Int, flags: Int): String {
            if (len == 0) return ""
            require(offset >= 0 && offset <= input.size) { "Bad offset: $offset, size: ${input.size}" }
            require(len >= 0 && offset + len <= input.size) { "Bad len: $len, offset: $offset, size: ${input.size}" }

            val isUrlSafe = (flags and URL_SAFE) != 0
            val noPadding = (flags and NO_PADDING) != 0
            val noWrap = (flags and NO_WRAP) != 0
            val useCrlf = (flags and CRLF) != 0

            val baseEncoder = if (isUrlSafe) java.util.Base64.getUrlEncoder() else java.util.Base64.getEncoder()
            val encoder = if (noPadding) baseEncoder.withoutPadding() else baseEncoder

            val slice = if (offset == 0 && len == input.size) input else input.copyOfRange(offset, offset + len)
            val rawEncoded = encoder.encodeToString(slice)

            if (noWrap) {
                return rawEncoded
            }

            val lineSeparator = if (useCrlf) "\r\n" else "\n"
            val sb = StringBuilder(rawEncoded.length + (rawEncoded.length / 76 + 1) * lineSeparator.length)
            var i = 0
            while (i < rawEncoded.length) {
                val end = minOf(i + 76, rawEncoded.length)
                sb.append(rawEncoded, i, end)
                sb.append(lineSeparator)
                i = end
            }
            return sb.toString()
        }

        private fun decodeInternal(s: String, flags: Int): ByteArray {
            // Strip whitespace as Android's Base64 decoder does
            val sb = StringBuilder(s.length)
            for (i in 0 until s.length) {
                val c = s[i]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') continue
                sb.append(c)
            }
            if (sb.isEmpty()) return ByteArray(0)

            var clean = sb.toString()

            // Verify padding placement: '=' cannot be followed by non-padding characters
            val paddingIndex = clean.indexOf('=')
            if (paddingIndex != -1) {
                for (j in paddingIndex until clean.length) {
                    if (clean[j] != '=') {
                        throw IllegalArgumentException("bad base-64: non-padding character '${clean[j]}' after padding '=' at position $j")
                    }
                }
            }

            // Convert URL-safe characters (- and _) to standard (+ and /)
            if ((flags and URL_SAFE) != 0 || clean.contains('-') || clean.contains('_')) {
                clean = clean.replace('-', '+').replace('_', '/')
            }

            // Trim padding to calculate data length
            var lastNonPad = clean.length - 1
            while (lastNonPad >= 0 && clean[lastNonPad] == '=') {
                lastNonPad--
            }
            val unpadded = clean.substring(0, lastNonPad + 1)

            // A remainder of 1 cannot represent any complete byte and is invalid in Base64
            val rem = unpadded.length % 4
            if (rem == 1) {
                throw IllegalArgumentException("bad base-64: input length modulo 4 cannot be 1")
            }

            // Pad up to a multiple of 4 as expected by Java Base64 decoder
            val properlyPadded = when (rem) {
                2 -> unpadded + "=="
                3 -> unpadded + "="
                else -> unpadded
            }

            return try {
                java.util.Base64.getDecoder().decode(properlyPadded)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("bad base-64: ${e.message}", e)
            }
        }
    }
}
