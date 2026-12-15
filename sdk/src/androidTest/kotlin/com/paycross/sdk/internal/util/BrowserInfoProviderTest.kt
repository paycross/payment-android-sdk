package com.paycross.sdk.internal.util

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import com.paycross.sdk.internal.api.PayCrossApi
import com.paycross.sdk.internal.api.models.CardData
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class BrowserInfoProviderTest {

    private lateinit var server: MockWebServer

    @Before
    fun startServer() {
        server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"success":true,"transaction_id":"tx-1"}"""))
        server.start()
    }

    @After
    fun stopServer() {
        server.shutdown()
    }

    @Test
    fun submitRequestCarriesDeviceTypeOsAndModelOfThisDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(PayCrossApi::class.java)

        runBlocking {
            api.submitCard(
                "key-1",
                SubmitCardRequest(
                    session = "jwt-token",
                    paymentMethod = "card",
                    card = CardData(savedUuid = "6f9619ff-8b86-d011-b42d-00cf4fc964ff", cvv = "123"),
                    browserInfo = BrowserInfoProvider.collect(context)
                )
            )
        }

        val recorded = requireNotNull(server.takeRequest(10, TimeUnit.SECONDS)) { "no request reached the server" }
        val browser = JsonParser.parseString(recorded.body.readUtf8())
            .asJsonObject.getAsJsonObject("browser_info")

        val width = context.resources.configuration.smallestScreenWidthDp
        when {
            width <= 0 || width == Int.MAX_VALUE -> assertFalse(browser.has("device_type"))
            width >= 600 -> assertEquals("tablet", browser.get("device_type").asString)
            else -> assertEquals("phone", browser.get("device_type").asString)
        }
        assertEquals("Android " + Build.VERSION.RELEASE, browser.get("device_os").asString)
        if (browser.has("device_model")) {
            val model = browser.get("device_model").asString
            assertTrue(model.contains(Build.MODEL))
            assertTrue(model.length <= 64)
        }
        for (key in listOf("device_type", "device_os", "device_model")) {
            if (browser.has(key)) {
                val value = browser.get(key).asString
                assertTrue("$key holds a control character", value.none { it.isISOControl() })
            }
        }
    }
}
