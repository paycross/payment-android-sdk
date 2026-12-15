package com.paycross.sdk.internal.api

import com.paycross.sdk.BuildConfig
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.models.BrowserInfo
import com.paycross.sdk.internal.api.models.CardData
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class ApiClientTest {
    @Before
    fun setup() {
        PayCross.reset()
        ClientIdentity.reset()
    }

    @After
    fun tearDown() {
        PayCross.reset()
        ClientIdentity.reset()
    }

    private val platformAgent = "PayCross-Android/" + BuildConfig.SDK_VERSION

    @Test
    fun `every api call carries the platform User-Agent and keeps its own headers`() {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setBody("{}")) }
            server.enqueue(MockResponse().setResponseCode(204))
            val api = ApiClient.createApi(server.url("/").toString())

            runBlocking {
                api.getSession("s1", "Bearer tok")
                api.submitCard(
                    "key-1",
                    SubmitCardRequest(
                        session = "jwt",
                        paymentMethod = "card",
                        card = CardData(cvv = "123"),
                        browserInfo = BrowserInfo(
                            userAgent = "ua",
                            screenWidth = 1,
                            screenHeight = 1,
                            colorDepth = 24,
                            timezoneOffset = 0,
                            language = "en",
                            acceptHeader = "text/html",
                            javaEnabled = false,
                            javascriptEnabled = true
                        )
                    )
                )
                api.getStatus("t1")
                api.deleteSavedCard("Bearer tok", "u1")
            }

            val requests = List(4) { server.takeRequest() }
            assertEquals(
                listOf("/session/s1", "/submit-card", "/status/t1", "/saved-cards/u1"),
                requests.map { it.path }
            )
            requests.forEach {
                assertEquals(listOf(platformAgent), it.headers.values("User-Agent"))
            }
            assertEquals("Bearer tok", requests[0].getHeader("Authorization"))
            assertEquals("key-1", requests[1].getHeader("Idempotency-Key"))
            assertEquals("Bearer tok", requests[3].getHeader("Authorization"))
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `a wrapper registration shows in the next request, whenever it is made, and the last valid one wins`() {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setBody("{}")) }
            ClientIdentity.register("Flutter", "0.9.0")
            val api = ApiClient.createApi(server.url("/").toString())

            runBlocking { api.getStatus("t1") }
            ClientIdentity.register("Flutter", "0.9.1")
            runBlocking { api.getStatus("t2") }
            ClientIdentity.register("Bad Name", "1")
            runBlocking { api.getStatus("t3") }

            val agents = List(3) { server.takeRequest().headers.values("User-Agent") }
            assertEquals(
                listOf(
                    listOf("PayCross-Flutter/0.9.0 $platformAgent"),
                    listOf("PayCross-Flutter/0.9.1 $platformAgent"),
                    listOf("PayCross-Flutter/0.9.1 $platformAgent")
                ),
                agents
            )
        }
    }

    @Test
    fun `the interceptor replaces a User-Agent the request already has`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse())
            val client = OkHttpClient.Builder().addInterceptor(ClientIdentityInterceptor()).build()
            val request = Request.Builder()
                .url(server.url("/"))
                .header("User-Agent", "custom/1")
                .build()

            client.newCall(request).execute().close()

            assertEquals(listOf(platformAgent), server.takeRequest().headers.values("User-Agent"))
        }
    }

    @Test
    fun `get caches the api instance`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        assertSame(ApiClient.get(), ApiClient.get())
    }

    @Test
    fun `switching environment rebuilds the api instance`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        val staging = ApiClient.get()

        PayCross.init(environment = PayCrossEnvironment.PRODUCTION)

        assertNotSame(staging, ApiClient.get())
    }

    @Test
    fun `re-initializing the same environment keeps the cached instance`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        val first = ApiClient.get()

        PayCross.init(environment = PayCrossEnvironment.STAGING, brandColor = 0xFF00FF00.toInt())

        assertSame(first, ApiClient.get())
    }
}
