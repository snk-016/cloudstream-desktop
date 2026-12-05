package android.view

open class View {
    companion object {
        const val LAYER_TYPE_NONE = 0
        const val LAYER_TYPE_SOFTWARE = 1
        const val LAYER_TYPE_HARDWARE = 2
    }
    open var layoutParams: ViewGroup.LayoutParams? = null
    open var alpha: Float = 1.0f
    open var translationX: Float = 0.0f
    open var translationY: Float = 0.0f
    open var elevation: Float = 0.0f
    open var isFocusable: Boolean = true
    open var isFocusableInTouchMode: Boolean = true
    open var isClickable: Boolean = true
    open fun dispatchTouchEvent(event: MotionEvent?): Boolean = false
    open fun postDelayed(action: Runnable?, delayMillis: Long): Boolean = false
    open fun setBackgroundColor(color: Int) {}
    open fun setOnClickListener(listener: Any?) {}
    open fun setLayerType(layerType: Int, paint: Any?) {}
}

open class ViewGroup : View() {
    open class LayoutParams(var width: Int = 0, var height: Int = 0) {
        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }

    open class MarginLayoutParams(width: Int = 0, height: Int = 0) : LayoutParams(width, height) {
        var topMargin: Int = 0
        var bottomMargin: Int = 0
        var leftMargin: Int = 0
        var rightMargin: Int = 0
        var marginStart: Int = 0
        var marginEnd: Int = 0
        fun setMargins(left: Int, top: Int, right: Int, bottom: Int) {
            leftMargin = left
            topMargin = top
            rightMargin = right
            bottomMargin = bottom
        }
    }

    open fun addView(child: View?) {}
    open fun addView(child: View?, params: LayoutParams?) {}
    open fun removeView(child: View?) {}
}

class MotionEvent private constructor() {
    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        @JvmStatic
        fun obtain(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float, metaState: Int): MotionEvent = MotionEvent()
    }
    fun recycle() {}
}
