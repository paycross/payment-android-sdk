package com.paycross.sdk.internal.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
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
import java.net.URISyntaxException
import java.net.URLEncoder

private val RETURN_HOSTS_SUFFIXES = listOf("pay-cross.com", "test-pay-cross.com")
private const val URL_ENCODING = "UTF-8"
private const val MAX_APP_LINK_LENGTH = 64 * 1024
private val URL_SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")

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
            val onAppLink = appLinkHandler(hidden) { view, url -> openAppLink(context, view, url) }
            createSecureWebView(context, action.url, onComplete, onError, onAppLink)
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
    onError: (String) -> Unit,
    onAppLink: (WebView, String) -> Unit
): WebView {
    return WebView(context).apply {
        configureSecureSettings()
        webViewClient = createWebViewClient(actionUrl, onComplete, onError, onAppLink)
    }
}

internal enum class ThreeDsLink { LOAD, OPEN_APP, BLOCK }

internal fun threeDsLink(url: String): ThreeDsLink =
    when (URL_SCHEME.find(url)?.groupValues?.get(1)?.lowercase()) {
        null, "http", "https", "about", "data", "blob" -> ThreeDsLink.LOAD
        "file", "content", "javascript" -> ThreeDsLink.BLOCK
        else -> ThreeDsLink.OPEN_APP
    }

internal fun appLinkHandler(hidden: Boolean, open: (WebView, String) -> Unit): (WebView, String) -> Unit =
    { view, url -> if (!hidden) open(view, url) }

internal data class AppLink(val intent: Intent?, val fallbackUrl: String?)

internal fun appLink(url: String, ownPackage: String, handlerPackages: (Intent) -> List<String>): AppLink {
    // WHY: a huge address overflows the Binder transaction, which throws a bare RuntimeException.
    if (url.length > MAX_APP_LINK_LENGTH) return AppLink(null, null)
    val intent = try {
        if (url.startsWith("intent:", ignoreCase = true)) {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }
    } catch (e: URISyntaxException) {
        return AppLink(null, null)
    } catch (e: IllegalArgumentException) {
        return AppLink(null, null)
    }
    val fallbackUrl = intent.getStringExtra("browser_fallback_url")
    intent.action = Intent.ACTION_VIEW
    intent.selector = null
    intent.component = null
    intent.clipData = null
    intent.replaceExtras(null as Bundle?)
    intent.addCategory(Intent.CATEGORY_BROWSABLE)
    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
    val blocked = intent.data?.let { threeDsLink(it.toString()) == ThreeDsLink.BLOCK } == true ||
        intent.`package` == ownPackage ||
        ownPackage in handlerPackages(intent)
    return AppLink(intent.takeUnless { blocked }, fallbackUrl)
}

@SuppressLint("QueryPermissionsNeeded")
private fun openAppLink(context: Context, view: WebView, url: String) {
    val link = appLink(url, context.packageName) { intent ->
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }
    }
    val intent = link.intent ?: return
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        view.loadFallback(link.fallbackUrl)
    } catch (e: SecurityException) {
        view.loadFallback(link.fallbackUrl)
    }
}

internal fun WebView.loadFallback(url: String?) {
    if (url?.startsWith("https://") == true) loadUrl(url)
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
    onError: (String) -> Unit,
    onAppLink: (WebView, String) -> Unit = { _, _ -> }
): WebViewClient {
    val mainFrameUrls = mutableSetOf(actionUrl)
    var launchedWithoutTap = false
    return object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            return when (threeDsLink(url)) {
                ThreeDsLink.LOAD -> false
                ThreeDsLink.BLOCK -> true
                ThreeDsLink.OPEN_APP -> {
                    // WHY: real bank pages start their app by script, but a script loop must not trap the shopper.
                    if (request.isForMainFrame && (request.hasGesture() || !launchedWithoutTap)) {
                        if (!request.hasGesture()) launchedWithoutTap = true
                        onAppLink(view, url)
                    }
                    true
                }
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            mainFrameUrls += url
            launchedWithoutTap = false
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
            if (request.isForMainFrame && threeDsLink(request.url.toString()) == ThreeDsLink.LOAD) {
                onError(error.description.toString())
            }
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
