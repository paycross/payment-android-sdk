package com.paycross.sdk.internal.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import com.paycross.sdk.R
import com.paycross.sdk.internal.api.models.ThreeDsAction
import java.net.URI
import java.net.URLEncoder

private val RETURN_HOSTS_SUFFIXES = listOf("pay-cross.com", "test-pay-cross.com")
private const val URL_ENCODING = "UTF-8"

// EMV 3DS requires exact form field names, and some providers send variants such as cReq.
private val FORM_FIELD_NORMALIZATION = mapOf(
    "cReq" to "creq",
    "CReq" to "creq",
    "threeds_method_data" to "threeDSMethodData"
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ThreeDsWebView(
    action: ThreeDsAction,
    modifier: Modifier = Modifier,
    onComplete: () -> Unit,
    onError: (String) -> Unit,
    hidden: Boolean = false
) {
    val context = LocalContext.current
    val title = pcStringResource(R.string.paycross_threeds_title)
    val hostModifier = if (hidden) modifier else modifier.semantics { paneTitle = title }

    key(action) {
        val webView = remember {
            createSecureWebView(context, action.url, onComplete, onError)
        }

        LaunchedEffect(webView) {
            if (action.method.equals("GET", ignoreCase = true)) {
                webView.loadUrl(action.url)
            } else {
                webView.postUrl(action.url, encodeFormData(action.data).toByteArray())
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                webView.stopLoading()
                webView.clearHistory()
                webView.destroy()
            }
        }

        // The modifier sits on a wrapping Box, not the AndroidView, so the WebView measures to the Box's constraints.
        Box(modifier = hostModifier, propagateMinConstraints = true) {
            AndroidView(
                factory = { webView },
                update = { view ->
                    view.importantForAccessibility = if (hidden) {
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    } else {
                        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    }
                }
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createSecureWebView(
    context: android.content.Context,
    actionUrl: String,
    onComplete: () -> Unit,
    onError: (String) -> Unit
): WebView {
    return WebView(context).apply {
        configureSecureSettings()
        webViewClient = createWebViewClient(actionUrl, onComplete, onError)
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureSecureSettings() {
    settings.apply {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        cacheMode = WebSettings.LOAD_NO_CACHE
    }
}

internal fun createWebViewClient(
    actionUrl: String,
    onComplete: () -> Unit,
    onError: (String) -> Unit
): WebViewClient {
    val mainFrameUrls = mutableSetOf(actionUrl)
    return object : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            mainFrameUrls += url
        }

        override fun onReceivedSslError(
            view: WebView,
            handler: SslErrorHandler,
            error: SslError
        ) {
            handler.cancel()
            if (isMainFrameSslError(error.url, mainFrameUrls)) onError("SSL certificate error")
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (isCompletionUrl(url, actionUrl)) {
                onComplete()
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (request.isForMainFrame) onError(error.description.toString())
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onError("render process gone")
            return true
        }
    }
}

// The action URL can itself be on a PayCross host (the sandbox's simulated ACS) and must not complete the step.
internal fun isCompletionUrl(url: String, actionUrl: String): Boolean =
    url.trimEnd('/') != actionUrl.trimEnd('/') && isReturnUrl(url)

internal fun isReturnUrl(url: String): Boolean {
    val host = try {
        URI(url).host
    } catch (e: java.net.URISyntaxException) {
        null
    } ?: return false
    return RETURN_HOSTS_SUFFIXES.any { host == it || host.endsWith(".$it") }
}

internal fun isMainFrameSslError(errorUrl: String, mainFrameUrls: Collection<String>): Boolean {
    val host = hostOf(errorUrl) ?: return false
    return mainFrameUrls.any { hostOf(it).equals(host, ignoreCase = true) }
}

private fun hostOf(url: String): String? = try {
    URI(url).host
} catch (e: java.net.URISyntaxException) {
    null
}

internal fun encodeFormData(data: Map<String, String>?): String {
    if (data.isNullOrEmpty()) return ""

    return data.entries
        .filter { it.value.isNotEmpty() }
        .joinToString("&") { (key, value) ->
            val normalizedKey = FORM_FIELD_NORMALIZATION[key] ?: key
            "${URLEncoder.encode(normalizedKey, URL_ENCODING)}=${URLEncoder.encode(value, URL_ENCODING)}"
        }
}
