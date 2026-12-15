package com.paycross.sdk.internal.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paycross.sdk.internal.api.models.ThreeDsAction
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ThreeDsFingerprintRenderingTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: MockWebServer
    private lateinit var acsUrl: String
    private val seenPaths = mutableListOf<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        acsUrl = "http://127.0.0.1:${server.port}/acs"
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun serve(page: String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.requestUrl?.encodedPath) {
                    "/acs" -> MockResponse().setHeader("Content-Type", "text/html").setBody(page)
                    "/device.js" -> MockResponse().setHeader("Content-Type", "application/javascript")
                    "/collected" -> MockResponse().setBody("ok")
                    else -> MockResponse().setResponseCode(404)
                }
        }
    }

    private fun awaitRequestTo(
        path: String,
        reason: String,
        timeoutMillis: Long = REQUEST_TIMEOUT_MS
    ): RecordedRequest {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (true) {
            val remaining = deadline - System.nanoTime()
            val request = if (remaining > 0) server.takeRequest(remaining, TimeUnit.NANOSECONDS) else null
            if (request == null) {
                throw AssertionError("$reason (no request to $path within $timeoutMillis ms; paths seen: $seenPaths)")
            }
            val seen = request.requestUrl?.encodedPath ?: request.path.orEmpty()
            seenPaths.add(seen)
            if (seen == path) return request
        }
    }

    private fun action() = ThreeDsAction(
        url = acsUrl,
        method = "POST",
        data = mapOf("threeDSMethodData" to "probe")
    )

    private fun showFingerprintWebView(host: Modifier) {
        compose.setContent {
            ThreeDsWebView(
                action = action(),
                onComplete = {},
                onError = {},
                modifier = host
            )
        }
    }

    private fun postFingerprintPage(host: Modifier): RecordedRequest {
        serve(FINGERPRINT_PAGE)
        showFingerprintWebView(host)

        val initial = awaitRequestTo("/acs", "the WebView never posted the 3DS method data at all")
        assertEquals("POST", initial.method)
        return awaitRequestTo(
            "/collected",
            "script in the ACS page did not run: a 1dp, alpha-0 WebView is throttled, " +
                "so the fingerprint silently fails to post device data"
        )
    }

    private companion object {
        const val FINGERPRINT = "paycross.test.fingerprint"
        const val REQUEST_TIMEOUT_MS = 20_000L
        const val INERT_PAGE = "<html><body>no script</body></html>"
        val FINGERPRINT_PAGE = """
            <html><body>
              <form id="f" method="POST" action="/collected">
                <input type="hidden" name="threeDSMethodData" value="probe" />
              </form>
              <script src="/device.js"></script>
              <script>document.getElementById('f').submit();</script>
            </body></html>
        """.trimIndent()
    }

    @Test
    fun hiddenFingerprintWebViewStillExecutesScriptAndPosts() {
        val submitted = postFingerprintPage(Modifier.size(1.dp).alpha(0f))

        assertTrue(
            "the auto-submitted form body did not survive",
            submitted.body.readUtf8().contains("threeDSMethodData=probe")
        )
        assertTrue(
            "the page's blocking script was not fetched before the form post: $seenPaths",
            seenPaths.indexOf("/device.js") in 0 until seenPaths.indexOf("/collected")
        )
    }

    @Test
    fun theHiddenFingerprintWebViewIsStillOneDipAcross() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        compose.setContent {
            ThreeDsWebView(
                action = action(),
                onComplete = {},
                onError = {},
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f)
                    .testTag(FINGERPRINT)
            )
        }

        compose.onNodeWithTag(FINGERPRINT, useUnmergedTree = true)
            .onChildren()
            .onFirst()
            .assertWidthIsEqualTo(1.dp)
            .assertHeightIsEqualTo(1.dp)
    }

    @Test
    fun fullSizeWebViewExecutesScriptAndPosts() {
        postFingerprintPage(Modifier.size(320.dp))
    }

    @Test
    fun awaitingAPostThatNeverComesFailsAndNamesThePathsSeen() {
        serve(INERT_PAGE)
        showFingerprintWebView(Modifier.size(1.dp).alpha(0f))
        awaitRequestTo("/acs", "the WebView never requested the page")

        val failure = assertThrows(AssertionError::class.java) {
            awaitRequestTo("/collected", "no form post", timeoutMillis = 2_000)
        }

        val message = failure.message.orEmpty()
        assertTrue(message, message.contains("/collected") && message.contains("/acs"))
    }
}
