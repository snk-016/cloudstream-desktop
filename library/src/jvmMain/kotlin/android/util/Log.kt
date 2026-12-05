package android.util

import java.io.PrintWriter
import java.io.StringWriter

/**
 * JVM compatibility shim for [android.util.Log].
 *
 * Provides Android-compatible logging methods for JVM desktop targets, allowing
 * CloudStream community providers to log deterministically without the Android SDK.
 */
class Log private constructor() {
    companion object {
        /** Priority constant for the println method; use Log.v. */
        const val VERBOSE: Int = 2

        /** Priority constant for the println method; use Log.d. */
        const val DEBUG: Int = 3

        /** Priority constant for the println method; use Log.i. */
        const val INFO: Int = 4

        /** Priority constant for the println method; use Log.w. */
        const val WARN: Int = 5

        /** Priority constant for the println method; use Log.e. */
        const val ERROR: Int = 6

        /** Priority constant for the println method; use Log.wtf. */
        const val ASSERT: Int = 7

        /**
         * Checks to see whether or not a log for the specified tag is loggable at the specified level.
         */
        @JvmStatic
        fun isLoggable(tag: String?, level: Int): Boolean {
            return level in VERBOSE..ASSERT
        }

        /**
         * Send a [VERBOSE] log message.
         */
        @JvmStatic
        fun v(tag: String?, msg: String?): Int = printlnInternal(VERBOSE, tag, msg, null)

        /**
         * Send a [VERBOSE] log message and log the exception.
         */
        @JvmStatic
        fun v(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(VERBOSE, tag, msg, tr)

        /**
         * Send a [DEBUG] log message.
         */
        @JvmStatic
        fun d(tag: String?, msg: String?): Int = printlnInternal(DEBUG, tag, msg, null)

        /**
         * Send a [DEBUG] log message and log the exception.
         */
        @JvmStatic
        fun d(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(DEBUG, tag, msg, tr)

        /**
         * Send an [INFO] log message.
         */
        @JvmStatic
        fun i(tag: String?, msg: String?): Int = printlnInternal(INFO, tag, msg, null)

        /**
         * Send an [INFO] log message and log the exception.
         */
        @JvmStatic
        fun i(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(INFO, tag, msg, tr)

        /**
         * Send a [WARN] log message.
         */
        @JvmStatic
        fun w(tag: String?, msg: String?): Int = printlnInternal(WARN, tag, msg, null)

        /**
         * Send a [WARN] log message and log the exception.
         */
        @JvmStatic
        fun w(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(WARN, tag, msg, tr)

        /**
         * Send a [WARN] log message with only the exception.
         */
        @JvmStatic
        fun w(tag: String?, tr: Throwable?): Int = printlnInternal(WARN, tag, tr?.message ?: "", tr)

        /**
         * Send an [ERROR] log message.
         */
        @JvmStatic
        fun e(tag: String?, msg: String?): Int = printlnInternal(ERROR, tag, msg, null)

        /**
         * Send an [ERROR] log message and log the exception.
         */
        @JvmStatic
        fun e(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(ERROR, tag, msg, tr)

        /**
         * What a Terrible Failure: Report an exception that should never happen.
         */
        @JvmStatic
        fun wtf(tag: String?, msg: String?): Int = printlnInternal(ASSERT, tag, msg, null)

        /**
         * What a Terrible Failure: Report an exception that should never happen.
         */
        @JvmStatic
        fun wtf(tag: String?, tr: Throwable?): Int = printlnInternal(ASSERT, tag, tr?.message ?: "", tr)

        /**
         * What a Terrible Failure: Report an exception that should never happen.
         */
        @JvmStatic
        fun wtf(tag: String?, msg: String?, tr: Throwable?): Int = printlnInternal(ASSERT, tag, msg, tr)

        /**
         * Low-level logging call.
         */
        @JvmStatic
        fun println(priority: Int, tag: String?, msg: String?): Int = printlnInternal(priority, tag, msg, null)

        /**
         * Handy function to get a loggable stack trace from a Throwable.
         */
        @JvmStatic
        fun getStackTraceString(tr: Throwable?): String {
            if (tr == null) return ""
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            tr.printStackTrace(pw)
            pw.flush()
            return sw.toString()
        }

        private fun printlnInternal(priority: Int, tag: String?, msg: String?, tr: Throwable?): Int {
            val levelChar = when (priority) {
                VERBOSE -> 'V'
                DEBUG -> 'D'
                INFO -> 'I'
                WARN -> 'W'
                ERROR -> 'E'
                ASSERT -> 'A'
                else -> '?'
            }
            val safeTag = tag ?: "null"
            val safeMsg = msg ?: ""
            val header = "[$levelChar/$safeTag] $safeMsg"

            if (priority >= WARN) {
                System.err.println(header)
                tr?.printStackTrace(System.err)
            } else {
                println(header)
                tr?.printStackTrace(System.out)
            }

            return header.length + (if (tr != null) 32 else 0)
        }
    }
}
