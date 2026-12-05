package android.widget

import android.content.Context
import android.view.View
import android.view.ViewGroup

open class FrameLayout(context: Context? = null) : ViewGroup() {
    open class LayoutParams(width: Int = 0, height: Int = 0, var gravity: Int = 0) : ViewGroup.MarginLayoutParams(width, height)
}

open class TextView(context: Context? = null) : View() {
    var text: CharSequence? = null
    fun setTextColor(color: Int) {}
}

open class Button(context: Context? = null) : TextView(context)
