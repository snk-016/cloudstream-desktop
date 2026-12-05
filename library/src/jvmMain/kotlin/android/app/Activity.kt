package android.app

import android.content.Context
import android.content.res.Resources
import android.view.View

open class Activity : Context() {
    open val isFinishing: Boolean = false
    open val resources: Resources = Resources()
    open var requestedOrientation: Int = 0
    open fun <T : View> findViewById(id: Int): T? = null
}

open class Dialog(context: Context? = null, themeResId: Int = 0) {
    open val isShowing: Boolean = false
    open fun show() {}
    open fun dismiss() {}
    open fun setOnDismissListener(listener: Any?) {}
}
