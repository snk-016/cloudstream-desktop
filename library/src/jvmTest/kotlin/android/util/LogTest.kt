package android.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogTest {

    @Test
    fun testPriorityConstantsMatchAndroidSdk() {
        assertEquals(2, Log.VERBOSE)
        assertEquals(3, Log.DEBUG)
        assertEquals(4, Log.INFO)
        assertEquals(5, Log.WARN)
        assertEquals(6, Log.ERROR)
        assertEquals(7, Log.ASSERT)
    }

    @Test
    fun testIsLoggable() {
        assertTrue(Log.isLoggable("TestTag", Log.VERBOSE))
        assertTrue(Log.isLoggable("TestTag", Log.DEBUG))
        assertTrue(Log.isLoggable("TestTag", Log.INFO))
        assertTrue(Log.isLoggable("TestTag", Log.WARN))
        assertTrue(Log.isLoggable("TestTag", Log.ERROR))
        assertTrue(Log.isLoggable("TestTag", Log.ASSERT))
        assertTrue(!Log.isLoggable("TestTag", 1))
        assertTrue(!Log.isLoggable("TestTag", 8))
    }

    @Test
    fun testLogMethodsReturnPositiveInt() {
        val tag = "CloudStreamTest"
        val msg = "Testing deterministic JVM logging"

        assertTrue(Log.v(tag, msg) > 0)
        assertTrue(Log.d(tag, msg) > 0)
        assertTrue(Log.i(tag, msg) > 0)
        assertTrue(Log.w(tag, msg) > 0)
        assertTrue(Log.e(tag, msg) > 0)
        assertTrue(Log.wtf(tag, msg) > 0)
        assertTrue(Log.println(Log.INFO, tag, msg) > 0)
    }

    @Test
    fun testLogWithThrowableReturnsPositiveInt() {
        val tag = "ErrorTest"
        val msg = "Operation failed"
        val error = RuntimeException("Synthetic failure")

        assertTrue(Log.v(tag, msg, error) > 0)
        assertTrue(Log.d(tag, msg, error) > 0)
        assertTrue(Log.i(tag, msg, error) > 0)
        assertTrue(Log.w(tag, msg, error) > 0)
        assertTrue(Log.w(tag, error) > 0)
        assertTrue(Log.e(tag, msg, error) > 0)
        assertTrue(Log.wtf(tag, error) > 0)
        assertTrue(Log.wtf(tag, msg, error) > 0)
    }

    @Test
    fun testNullSafetyInLogging() {
        // Should not throw NPE when tag or message is null
        assertTrue(Log.d(null, "Msg with null tag") > 0)
        assertTrue(Log.d("Tag", null as String?) >= 0)
        assertTrue(Log.e(null, null, null) >= 0)
        assertTrue(Log.w(null, null as Throwable?) >= 0)
    }

    @Test
    fun testGetStackTraceString() {
        assertEquals("", Log.getStackTraceString(null))

        val ex = IllegalStateException("Sample error for trace")
        val trace = Log.getStackTraceString(ex)
        assertTrue(trace.contains("IllegalStateException"), "Trace should include exception class")
        assertTrue(trace.contains("Sample error for trace"), "Trace should include exception message")
        assertTrue(trace.contains("at "), "Trace should include stack frames")
    }
}
