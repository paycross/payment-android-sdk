package com.paycross.sdk.internal.ui

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.FieldDefinition
import com.paycross.sdk.internal.api.models.FieldGroup
import com.paycross.sdk.internal.api.models.SaveCardConfig
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val WAIT_MS = 10_000L
private const val SHOW_IME_WITH_HARD_KEYBOARD = "show_ime_with_hard_keyboard"

@RunWith(AndroidJUnit4::class)
class PaymentSheetInsetsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val claims = JwtClaims(
        sessionId = "session-123",
        merchantId = "merchant-456",
        customerId = "customer-1",
        brandingId = null,
        amount = 1234,
        currency = "EUR",
        expiresAt = null
    )

    private var savedImeSetting = "null"

    @Before
    fun setUp() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        savedImeSetting = shell("settings get secure $SHOW_IME_WITH_HARD_KEYBOARD")
        shell("settings put secure $SHOW_IME_WITH_HARD_KEYBOARD 1")
    }

    @After
    fun restoreKeyboardSetting() {
        shell(
            if (savedImeSetting == "null") {
                "settings delete secure $SHOW_IME_WITH_HARD_KEYBOARD"
            } else {
                "settings put secure $SHOW_IME_WITH_HARD_KEYBOARD $savedImeSetting"
            }
        )
    }

    @Test
    fun payButtonAndFocusedFieldStayInsideSafeDrawingWithKeyboardOpen() {
        showSheet()
        openKeyboardOnCardNumber()

        compose.waitUntil(WAIT_MS) { insideSafeDrawing(TestTags.CARD_NUMBER) }
        assertTrue("Pay button inside safe drawing", insideSafeDrawing(TestTags.PAY_BUTTON))
        assertTrue("card number field inside safe drawing", insideSafeDrawing(TestTags.CARD_NUMBER))
    }

    @Test
    fun savesSheetScreenshotsWithKeyboardClosedAndOpen() {
        showSheet()
        compose.waitForIdle()
        val directory = requireNotNull(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
        )
        val closed = File(directory, "sheet-keyboard-closed.png")
        val open = File(directory, "sheet-keyboard-open.png")

        save(compose.onRoot().captureToImage(), closed)
        openKeyboardOnCardNumber()
        compose.waitForIdle()
        save(compose.onRoot().captureToImage(), open)

        assertTrue(closed.length() > 0)
        assertTrue(open.length() > 0)
    }

    private fun showSheet() {
        compose.setContent {
            PaymentSheet {
                CardFormScreen(
                    claims = claims,
                    sessionData = sessionData(),
                    selectedSavedCardUuid = null,
                    onSubmit = { _, _ -> }
                )
            }
        }
    }

    private fun openKeyboardOnCardNumber() {
        compose.onNodeWithTag(TestTags.CARD_NUMBER).performClick()
        awaitKeyboardSettled()
    }

    private fun awaitKeyboardSettled() {
        val deadline = System.currentTimeMillis() + WAIT_MS
        var previous = -1
        while (true) {
            compose.waitForIdle()
            val current = imeHeight()
            if (current > 0 && current == previous) return
            check(System.currentTimeMillis() < deadline) { "keyboard did not settle within $WAIT_MS ms" }
            previous = current
        }
    }

    private fun insideSafeDrawing(tag: String): Boolean {
        val window = compose.onRoot().fetchSemanticsNode().boundsInWindow
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        val safe = compose.runOnUiThread { safeDrawingPx() }
        return node.top >= window.top + safe.top && node.bottom <= window.bottom - safe.bottom
    }

    private fun safeDrawingPx(): Insets {
        val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
        return requireNotNull(insets).getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime()
        )
    }

    private fun imeHeight(): Int = compose.runOnUiThread {
        ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    }

    private fun save(image: ImageBitmap, file: File) {
        FileOutputStream(file).use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
        }.trim()

    private fun sessionData() = SessionData(
        locale = null,
        returnUrl = null,
        successUrl = null,
        fieldGroups = listOf(
            FieldGroup(
                key = "billing",
                label = "Billing",
                fields = listOf(
                    FieldDefinition(
                        name = "city",
                        type = "text",
                        label = "City",
                        placeholder = null,
                        required = true,
                        readonly = null,
                        value = null,
                        condition = null,
                        options = null,
                        validation = null
                    )
                )
            )
        ),
        merchantCountry = null,
        saveCardConfig = SaveCardConfig(usage = "optional"),
        savedCards = emptyList(),
        savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = false),
        wallets = null,
        accountFunding = null,
        googlePay = null
    )
}
