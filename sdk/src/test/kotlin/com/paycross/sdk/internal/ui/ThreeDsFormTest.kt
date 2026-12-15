package com.paycross.sdk.internal.ui

import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Test

class ThreeDsFormTest {

    @Test
    fun `challenge cReq is normalized to lowercase creq`() {
        assertEquals("creq=abc123", encodeFormData(mapOf("cReq" to "abc123")))
        assertEquals("creq=abc123", encodeFormData(mapOf("CReq" to "abc123")))
        assertEquals("creq=abc123", encodeFormData(mapOf("creq" to "abc123")))
    }

    @Test
    fun `fingerprint threeDSMethodData passes through and snake variant is normalized`() {
        assertEquals(
            "threeDSMethodData=eyJ0",
            encodeFormData(mapOf("threeDSMethodData" to "eyJ0"))
        )
        assertEquals(
            "threeDSMethodData=eyJ0",
            encodeFormData(mapOf("threeds_method_data" to "eyJ0"))
        )
    }

    @Test
    fun `empty values are dropped and other keys pass through url-encoded`() {
        assertEquals("", encodeFormData(mapOf("cReq" to "")))
        assertEquals("", encodeFormData(null))
        assertEquals("a+b=c%26d", encodeFormData(mapOf("a b" to "c&d")))
    }

    @Test
    fun `initial action load on a paycross host does not complete the step`() {
        val sandboxAction = "https://checkout-api.test-pay-cross.com/api/sandbox/fingerprint?tx=tx-1"
        assertFalse(isCompletionUrl(sandboxAction, sandboxAction))
        assertFalse(isCompletionUrl("$sandboxAction/", sandboxAction))
        assertTrue(
            isCompletionUrl(
                "https://checkout-api.test-pay-cross.com/api/notification/sandbox/3ds_fingerprint/tx-1",
                sandboxAction
            )
        )
        assertFalse(isCompletionUrl("https://acs.bank.com/3ds/next", sandboxAction))
    }

    @Test
    fun `return url detection matches paycross hosts only`() {
        assertTrue(isReturnUrl("https://checkout-api.test-pay-cross.com/api/notification/nuvei/3ds_challenge/tx-1"))
        assertTrue(isReturnUrl("https://checkout.pay-cross.com/api/notification/x"))
        assertTrue(isReturnUrl("https://pay-cross.com/done"))
        assertFalse(isReturnUrl("https://acs.bank.com/3ds/challenge"))
        assertFalse(isReturnUrl("https://evil-pay-cross.com/phish"))
        assertFalse(isReturnUrl("not a url"))
    }

    @Test
    fun `ssl error ends the flow only for a main-frame host`() {
        val mainFrame = listOf("https://acs.bank.com/c")
        assertTrue(isMainFrameSslError("https://acs.bank.com/c", mainFrame))
        assertTrue(isMainFrameSslError("https://ACS.bank.com/x", mainFrame))
        assertFalse(isMainFrameSslError("https://cdn.metrics.example/p.js", mainFrame))
        assertFalse(isMainFrameSslError("not a url", mainFrame))
    }

    @Test
    fun `ssl error on a blank or empty url is not reported`() {
        val mainFrame = listOf("https://acs.bank.com/c", "about:blank")
        assertFalse(isMainFrameSslError("about:blank", mainFrame))
        assertFalse(isMainFrameSslError("", mainFrame))
    }

    @Test
    fun `ssl error on a page reached by redirect is reported`() {
        var error: String? = null
        val client = createWebViewClient(
            actionUrl = "https://acs.bank.com/c",
            onComplete = {},
            onError = { error = it }
        )
        val view = mockk<WebView>(relaxed = true)
        val handler = mockk<SslErrorHandler>(relaxed = true)
        val sslError = mockk<SslError>(relaxed = true)
        every { sslError.url } returns "https://redirected.bank.net/3ds/step"
        client.onPageStarted(view, "https://redirected.bank.net/3ds", null)
        client.onReceivedSslError(view, handler, sslError)
        assertEquals("SSL certificate error", error)
    }
}
