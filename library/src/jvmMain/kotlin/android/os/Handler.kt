package android.os

class Looper private constructor() {
    companion object {
        private val mainLooper = Looper()
        @JvmStatic
        fun getMainLooper(): Looper = mainLooper
    }
}

class Handler(val looper: Looper = Looper.getMainLooper()) {
    fun post(r: Runnable): Boolean {
        r.run()
        return true
    }

    fun postDelayed(r: Runnable, delayMillis: Long): Boolean {
        // Desktop stub: no-op background delay
        return true
    }

    fun removeCallbacksAndMessages(token: Any?) {}
}

object SystemClock {
    @JvmStatic
    fun uptimeMillis(): Long = System.currentTimeMillis()
}
