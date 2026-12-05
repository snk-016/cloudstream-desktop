package android.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Base64Test {

    // RFC 4648 standard test vectors
    private val rfcVectors = listOf(
        "" to "",
        "f" to "Zg==",
        "fo" to "Zm8=",
        "foo" to "Zm9v",
        "foob" to "Zm9vYg==",
        "fooba" to "Zm9vYmE=",
        "foobar" to "Zm9vYmFy"
    )

    @Test
    fun testRfc4648VectorsWithNoWrap() {
        for ((plain, expectedB64) in rfcVectors) {
            val encoded = Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            assertEquals(expectedB64, encoded, "Failed encoding for '$plain'")

            val decoded = Base64.decode(encoded, Base64.DEFAULT)
            assertEquals(plain, String(decoded, Charsets.UTF_8), "Failed decoding for '$encoded'")
        }
    }

    @Test
    fun testDefaultFlagAppendsTrailingNewline() {
        val input = "Hello, World!".toByteArray(Charsets.UTF_8)
        val encoded = Base64.encodeToString(input, Base64.DEFAULT)
        assertTrue(encoded.endsWith("\n"), "DEFAULT should end with newline: '$encoded'")
        assertEquals("SGVsbG8sIFdvcmxkIQ==\n", encoded)

        val decoded = Base64.decode(encoded, Base64.DEFAULT)
        assertEquals("Hello, World!", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun testNoWrapFlagOmitsNewline() {
        val input = "Hello, World!".toByteArray(Charsets.UTF_8)
        val encoded = Base64.encodeToString(input, Base64.NO_WRAP)
        assertEquals("SGVsbG8sIFdvcmxkIQ==", encoded)
        assertTrue(!encoded.contains("\n") && !encoded.contains("\r"))
    }

    @Test
    fun testNoPaddingFlagOmitsEquals() {
        val input = "fo".toByteArray(Charsets.UTF_8) // Normally "Zm8="
        val encoded = Base64.encodeToString(input, Base64.NO_PADDING or Base64.NO_WRAP)
        assertEquals("Zm8", encoded)

        val decoded = Base64.decode(encoded, Base64.DEFAULT)
        assertEquals("fo", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun testUrlSafeFlagReplacesChars() {
        // Byte sequence that produces + and / in standard Base64:
        // 0xFB, 0xEF, 0xBE (produces ++-- or +/...)
        val input = byteArrayOf(0xfb.toByte(), 0xef.toByte(), 0xbe.toByte(), 0xff.toByte())
        val standardEncoded = Base64.encodeToString(input, Base64.NO_WRAP)
        val urlSafeEncoded = Base64.encodeToString(input, Base64.URL_SAFE or Base64.NO_WRAP)

        assertTrue(standardEncoded.contains("+") || standardEncoded.contains("/"), "Standard must have + or /")
        assertTrue(!urlSafeEncoded.contains("+") && !urlSafeEncoded.contains("/"), "URL-safe must not have + or /")
        assertTrue(urlSafeEncoded.contains("-") || urlSafeEncoded.contains("_"), "URL-safe must have - or _")

        // Decoding URL-safe
        val decodedFromUrl = Base64.decode(urlSafeEncoded, Base64.URL_SAFE)
        assertEquals(input.toList(), decodedFromUrl.toList())

        // Even with DEFAULT flags, URL-safe inputs should decode gracefully
        val decodedWithDefault = Base64.decode(urlSafeEncoded, Base64.DEFAULT)
        assertEquals(input.toList(), decodedWithDefault.toList())
    }

    @Test
    fun testCrlfFlagUsesCarriageReturnNewline() {
        val longString = "A".repeat(100).toByteArray(Charsets.UTF_8)
        val encoded = Base64.encodeToString(longString, Base64.CRLF)
        assertTrue(encoded.contains("\r\n"), "CRLF flag should include \\r\\n")
        assertTrue(encoded.endsWith("\r\n"), "CRLF flag should end with \\r\\n")

        val decoded = Base64.decode(encoded, Base64.DEFAULT)
        assertEquals("A".repeat(100), String(decoded, Charsets.UTF_8))
    }

    @Test
    fun testLineWrappingAt76Chars() {
        // 57 raw bytes produce exactly 76 base64 chars
        // 60 raw bytes produce 80 base64 chars -> should wrap after 76
        val raw = ByteArray(60) { 'X'.code.toByte() }
        val encoded = Base64.encodeToString(raw, Base64.DEFAULT)

        val lines = encoded.split("\n").filter { it.isNotEmpty() }
        assertEquals(2, lines.size)
        assertEquals(76, lines[0].length)
        assertEquals(4, lines[1].length)

        val decoded = Base64.decode(encoded, Base64.DEFAULT)
        assertEquals(raw.toList(), decoded.toList())
    }

    @Test
    fun testOffsetAndLengthEncoding() {
        val full = "PREFIX_DATA_SUFFIX".toByteArray(Charsets.UTF_8)
        val offset = 7
        val len = 4 // "DATA"
        val encoded = Base64.encodeToString(full, offset, len, Base64.NO_WRAP)
        val expected = Base64.encodeToString("DATA".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        assertEquals(expected, encoded)

        val encodedBytes = Base64.encode(full, offset, len, Base64.NO_WRAP)
        assertEquals(expected, String(encodedBytes, Charsets.US_ASCII))
    }

    @Test
    fun testOffsetAndLengthDecoding() {
        val b64Full = "JUNK_SGVsbG8=_JUNK".toByteArray(Charsets.US_ASCII)
        val offset = 5
        val len = 8 // "SGVsbG8="
        val decoded = Base64.decode(b64Full, offset, len, Base64.DEFAULT)
        assertEquals("Hello", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun testDecodeToleratesWhitespace() {
        val dirty = "  SG V s\r\nbG8= \t\n "
        val decoded = Base64.decode(dirty, Base64.DEFAULT)
        assertEquals("Hello", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun testDecodeHandlesUnpaddedInputs() {
        // "YWJj" (4 chars = 3 bytes "abc")
        assertEquals("abc", String(Base64.decode("YWJj", Base64.DEFAULT), Charsets.UTF_8))
        // "YWJjZA" (6 chars = 4 bytes "abcd")
        assertEquals("abcd", String(Base64.decode("YWJjZA", Base64.DEFAULT), Charsets.UTF_8))
        // "YWJjZAE" (7 chars = 5 bytes "abcd\u0001")
        assertEquals(5, Base64.decode("YWJjZAE", Base64.DEFAULT).size)
    }

    @Test
    fun testEmptyInputHandling() {
        assertEquals("", Base64.encodeToString(ByteArray(0), Base64.DEFAULT))
        assertEquals(0, Base64.encode(ByteArray(0), Base64.DEFAULT).size)
        assertEquals(0, Base64.decode("", Base64.DEFAULT).size)
        assertEquals(0, Base64.decode(ByteArray(0), Base64.DEFAULT).size)
    }

    @Test
    fun testMalformedInputRejection() {
        // Modulo 4 == 1 cannot represent any complete byte
        assertFailsWith<IllegalArgumentException> {
            Base64.decode("a", Base64.DEFAULT)
        }
        assertFailsWith<IllegalArgumentException> {
            Base64.decode("YWJjZ", Base64.DEFAULT)
        }
        // Invalid characters
        assertFailsWith<IllegalArgumentException> {
            Base64.decode("aGVsbG8!=", Base64.DEFAULT)
        }
        assertFailsWith<IllegalArgumentException> {
            Base64.decode("bad#char", Base64.DEFAULT)
        }
        // Non-padding characters after padding '='
        assertFailsWith<IllegalArgumentException> {
            Base64.decode("a=bc", Base64.DEFAULT)
        }
    }

    @Test
    fun testConstantsValuesMatchAndroidSdk() {
        assertEquals(0, Base64.DEFAULT)
        assertEquals(1, Base64.NO_PADDING)
        assertEquals(2, Base64.NO_WRAP)
        assertEquals(4, Base64.CRLF)
        assertEquals(8, Base64.URL_SAFE)
        assertEquals(16, Base64.NO_CLOSE)
    }
}
