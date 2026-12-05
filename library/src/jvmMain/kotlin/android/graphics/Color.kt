package android.graphics

object Color {
    const val BLACK = -16777216
    const val DKGRAY = -12303292
    const val GRAY = -7829368
    const val LTGRAY = -3355444
    const val WHITE = -1
    const val RED = -65536
    const val GREEN = -16711936
    const val BLUE = -16776961
    const val YELLOW = -256
    const val CYAN = -16711681
    const val MAGENTA = -65281
    const val TRANSPARENT = 0

    fun parseColor(colorString: String): Int {
        if (colorString.startsWith("#")) {
            var color = colorString.substring(1).toLong(16)
            if (colorString.length == 7) {
                color = color or -0x1000000L
            }
            return color.toInt()
        }
        return 0
    }
}
