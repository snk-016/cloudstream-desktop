package android.graphics.drawable

open class Drawable

open class GradientDrawable : Drawable() {
    var shape: Int = 0
    fun setColor(color: Int) {}
    fun setCornerRadius(radius: Float) {}
}
