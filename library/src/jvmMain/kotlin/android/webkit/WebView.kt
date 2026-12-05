package android.webkit

import android.app.Activity
import android.graphics.Bitmap
import android.view.View
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import java.net.URI

open class WebView(context: Activity? = null) : View() {
    companion object {
        const val LAYER_TYPE_NONE = 0
        const val LAYER_TYPE_SOFTWARE = 1
        const val LAYER_TYPE_HARDWARE = 2
    }
    var settings: WebSettings = WebSettings()
    var webViewClient: WebViewClient? = null
    var webChromeClient: WebChromeClient? = null
    var url: String? = null

    fun evaluateJavascript(script: String, resultCallback: ((String?) -> Unit)? = null) {
        resultCallback?.invoke(null)
    }

    fun loadUrl(url: String?, headers: Map<String, String>? = null) {
        this.url = url
        if (!url.isNullOrBlank()) {
            val host = try { URI(url).host } catch (_: Throwable) { null }
            if (host != null) {
                WindowsWebViewSessionResolver.resolveSession(url, host)
            }
            webViewClient?.onPageStarted(this, url, null)
            webViewClient?.onPageFinished(this, url)
        }
    }

    fun destroy() {}
    fun stopLoading() {}
}

class WebSettings {
    companion object {
        const val LOAD_DEFAULT = -1
        const val LOAD_NORMAL = 0
        const val LOAD_CACHE_ELSE_NETWORK = 1
        const val LOAD_NO_CACHE = 2
        const val LOAD_CACHE_ONLY = 3
    }
    var cacheMode: Int = LOAD_DEFAULT
    var javaScriptEnabled: Boolean = false
    var domStorageEnabled: Boolean = false
    var databaseEnabled: Boolean = false
    var userAgentString: String? = null
    var useWideViewPort: Boolean = false
    var loadWithOverviewMode: Boolean = false
    var mediaPlaybackRequiresUserGesture: Boolean = false
}

open class WebViewClient {
    open fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {}
    open fun onPageFinished(view: WebView?, url: String?) {}
}

open class WebChromeClient
