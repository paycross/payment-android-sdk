package com.paycross.sdk

import com.paycross.sdk.internal.api.ClientIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(PayCrossWrapperApi::class)
class PayCrossTest {
    @Before
    fun setup() {
        PayCross.reset()
        ClientIdentity.reset()
    }

    @After
    fun tearDown() {
        ClientIdentity.reset()
    }

    @Test
    fun `init stores configuration`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        val config = PayCross.getConfigOrNull()
        assertNotNull(config)
        assertEquals(PayCrossEnvironment.STAGING, config?.environment)
    }

    @Test
    fun `init with brandColor stores color`() {
        PayCross.init(
            environment = PayCrossEnvironment.PRODUCTION,
            brandColor = 0xFF1E88E5.toInt()
        )
        val config = PayCross.getConfigOrNull()
        assertEquals(0xFF1E88E5.toInt(), config?.brandColor)
    }

    @Test
    fun `init stores an appearance`() {
        val appearance = PayCrossAppearance(light = PayCrossColors(brand = 0xFF1E88E5.toInt()))
        PayCross.init(environment = PayCrossEnvironment.STAGING, appearance = appearance)
        assertEquals(appearance, PayCross.requireConfig().appearance)
        assertEquals(appearance, PayCross.requireConfig().effectiveAppearance())
    }

    @Test
    fun `a deprecated brandColor becomes an appearance`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING, brandColor = 0xFF1E88E5.toInt())
        assertEquals(
            PayCrossAppearance.brand(0xFF1E88E5.toInt()),
            PayCross.requireConfig().effectiveAppearance()
        )
    }

    @Test
    fun `an appearance wins over a brandColor`() {
        val appearance = PayCrossAppearance(light = PayCrossColors(brand = 0xFF00A86B.toInt()))
        PayCross.init(
            environment = PayCrossEnvironment.STAGING,
            brandColor = 0xFF1E88E5.toInt(),
            appearance = appearance
        )
        assertEquals(appearance, PayCross.requireConfig().effectiveAppearance())
    }

    @Test
    fun `no colour of any kind leaves the appearance null`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        assertNull(PayCross.requireConfig().effectiveAppearance())
    }

    @Test
    fun `the brand factory fills both modes`() {
        val appearance = PayCrossAppearance.brand(0xFF1E88E5.toInt())
        assertEquals(0xFF1E88E5.toInt(), appearance.light?.brand)
        assertEquals(0xFF1E88E5.toInt(), appearance.dark?.brand)
        assertEquals(ThemeMode.SYSTEM, appearance.themeMode)
    }

    @Test(expected = IllegalStateException::class)
    fun `requireConfig throws if not initialized`() {
        PayCross.requireConfig()
    }

    @Test
    fun `requireConfig returns config after init`() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        val config = PayCross.requireConfig()
        assertEquals(PayCrossEnvironment.STAGING, config.environment)
    }

    @Test
    fun `test prefill is applied outside production`() {
        val prefill = TestCardPrefill(pan = "4111111111153220")
        PayCross.init(environment = PayCrossEnvironment.STAGING, testCardPrefill = prefill)
        assertEquals(prefill, PayCross.requireConfig().effectiveTestPrefill())
    }

    @Test
    fun `test prefill is ignored in production`() {
        PayCross.init(
            environment = PayCrossEnvironment.PRODUCTION,
            testCardPrefill = TestCardPrefill(pan = "4111111111153220")
        )
        assertEquals(null, PayCross.requireConfig().effectiveTestPrefill())
    }

    @Test
    fun `registerWrapper registers through the public function and ignores bad input`() {
        val expected = "PayCross-Flutter/0.9.0 PayCross-Android/" + BuildConfig.SDK_VERSION
        PayCross.registerWrapper("Flutter", "0.9.0")
        assertEquals(expected, ClientIdentity.userAgent())
        PayCross.registerWrapper("bad name!", "1")
        assertEquals(expected, ClientIdentity.userAgent())
    }

    @Test
    fun `the wrapper marker is an error-level opt-in`() {
        val marker = classText("PayCrossWrapperApi")
        assertTrue(marker.contains("Lkotlin/RequiresOptIn;"))
        assertTrue(marker.contains("Lkotlin/RequiresOptIn\$Level;"))
        assertTrue(marker.contains("ERROR"))
        assertFalse(marker.contains("WARNING"))
    }

    @Test
    fun `registerWrapper carries the marker`() {
        assertTrue(classText("PayCrossKt").contains("Lcom/paycross/sdk/PayCrossWrapperApi;"))
    }

    @Test
    fun `init and an environment change keep a registered wrapper`() {
        val expected = "PayCross-Flutter/0.9.0 PayCross-Android/" + BuildConfig.SDK_VERSION
        PayCross.reset()
        PayCross.registerWrapper("Flutter", "0.9.0")
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        assertEquals(expected, ClientIdentity.userAgent())
        PayCross.init(environment = PayCrossEnvironment.PRODUCTION)
        assertEquals(expected, ClientIdentity.userAgent())
    }

    private fun classText(simpleName: String): String {
        val stream = Class.forName("com.paycross.sdk.$simpleName")
            .getResourceAsStream("$simpleName.class")
        return requireNotNull(stream) { "missing $simpleName.class" }
            .use { String(it.readBytes(), Charsets.ISO_8859_1) }
    }
}
