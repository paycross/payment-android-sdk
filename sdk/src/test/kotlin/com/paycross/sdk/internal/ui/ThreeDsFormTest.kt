package com.paycross.sdk.internal.ui

import android.net.Uri
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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

    @Test
    fun `only web pages load in the challenge`() {
        val expected = mapOf(
            "https://a.b" to ThreeDsLink.LOAD,
            "about:blank" to ThreeDsLink.LOAD,
            "intent://x#Intent;end" to ThreeDsLink.OPEN_APP,
            "bankid:///" to ThreeDsLink.OPEN_APP,
            "FILE:///etc" to ThreeDsLink.BLOCK,
            "content://x" to ThreeDsLink.BLOCK,
            "javascript:1" to ThreeDsLink.BLOCK
        )
        assertEquals(expected, expected.mapValues { threeDsLink(it.key) })
    }

    @Test
    fun `a bank link is handed over and does not end the step`() {
        val errors = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val client = createWebViewClient(
            actionUrl = "https://acs.bank.com/c",
            onComplete = {},
            onError = { errors += it },
            onAppLink = { _, url -> opened += url }
        )
        val view = mockk<WebView>(relaxed = true)
        val bank = mainFrameRequest("bankid:///")
        val web = mainFrameRequest("https://acs.bank.com/next")
        val error = mockk<WebResourceError> { every { description } returns "failed" }

        assertTrue(client.shouldOverrideUrlLoading(view, bank))
        assertFalse(client.shouldOverrideUrlLoading(view, web))
        assertEquals(listOf("bankid:///"), opened)

        client.onReceivedError(view, bank, error)
        assertEquals(emptyList<String>(), errors)
        client.onReceivedError(view, web, error)
        assertEquals(listOf("failed"), errors)
    }

    private fun mainFrameRequest(address: String): WebResourceRequest {
        val uri = mockk<Uri>()
        every { uri.toString() } returns address
        return mockk {
            every { url } returns uri
            every { isForMainFrame } returns true
        }
    }
}
