package com.paycross.sdk.internal.ui

import android.os.Build
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.paycross.sdk.internal.api.models.ThreeDsAction
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ThreeDsLoadFailureTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: MockWebServer
    private val errors = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun mainFrameLoadFailureReportsOnError() {
        val port = server.port
        server.shutdown()

        compose.setChallenge("http://127.0.0.1:$port/acs")

        compose.waitUntil(30_000) { errors.isNotEmpty() }
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
    fun rendererCrashReportsOnErrorAndKeepsTheAppAlive() {
        compose.setChallenge("chrome://crash")

        compose.waitUntil(30_000) { errors.isNotEmpty() }
    }

    @Test
    fun failedSubResourceDoesNotReportOnError() {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/html")
                .setBody("""<img src="http://127.0.0.1:1/x.png" onerror="fetch('/img-failed')">""")
        )
        server.enqueue(MockResponse())

        compose.setChallenge(server.url("/acs").toString())

        var request: RecordedRequest? = server.takeRequest(20, TimeUnit.SECONDS)
        while (request != null && request.path != "/img-failed") {
            request = server.takeRequest(20, TimeUnit.SECONDS)
        }
        assertNotNull(request)

        compose.waitForIdle()
        Thread.sleep(500)
        assertTrue(errors.isEmpty())
    }

    private fun ComposeContentTestRule.setChallenge(url: String) {
        setContent {
            ThreeDsWebView(
                action = ThreeDsAction(url, "GET", emptyMap()),
                onComplete = {},
                onError = { errors.add(it) }
            )
        }
    }
}
