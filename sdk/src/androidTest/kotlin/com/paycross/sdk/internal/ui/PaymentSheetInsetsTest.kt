package com.paycross.sdk.internal.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.models.FieldDefinition
import com.paycross.sdk.internal.api.models.FieldGroup
import com.paycross.sdk.internal.api.models.SaveCardConfig
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.api.models.SessionResponse
import com.paycross.sdk.internal.repository.PaymentRepository
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

private const val WAIT_MS = 10_000L
private const val SHOW_IME_WITH_HARD_KEYBOARD = "show_ime_with_hard_keyboard"
private const val SCREENSHOT_DIR = "paycross-shots"
private val INPUT_METHOD_STATE = Regex("mInputShown|mCurMethodId|mShowRequested")

@RunWith(AndroidJUnit4::class)
class PaymentSheetInsetsTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6NDEwMjQ0NDgwMH0.sig" // fake unsigned JWT; gitleaks:allow

    private lateinit var scenario: ActivityScenario<PaymentActivity>
    private lateinit var activity: PaymentActivity
    private var savedImeSetting = "null"

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        PaymentRepositoryOverride.create = {
            object : PaymentRepository() {
                override suspend fun getSession(sessionId: String, sessionToken: String?): SessionResponse =
                    SessionResponse("session-123", "open", null, sessionData())
            }
        }
        savedImeSetting = shell("settings get secure $SHOW_IME_WITH_HARD_KEYBOARD")
        shell("settings put secure $SHOW_IME_WITH_HARD_KEYBOARD 1")
        scenario = ActivityScenario.launch<PaymentActivity>(PaymentActivity.newIntent(context, token))
        scenario.onActivity { activity = it }
    }

    @After
    fun tearDown() {
        scenario.close()
        PaymentRepositoryOverride.create = null
        shell(
            if (savedImeSetting == "null") {
                "settings delete secure $SHOW_IME_WITH_HARD_KEYBOARD"
            } else {
                "settings put secure $SHOW_IME_WITH_HARD_KEYBOARD $savedImeSetting"
            }
        )
    }

    @Test
    fun sheetStaysInsideSafeDrawingWithKeyboardClosed() {
        awaitSheet()
        captureScreenshot("sheet-keyboard-closed.png")
        assertSheetInsideSafeDrawing()
    }

    @Test
    fun sheetStaysInsideSafeDrawingWithKeyboardOpen() {
        awaitSheet()
        captureScreenshot("sheet-keyboard-closed.png")
        openKeyboardOnCardNumber()

        compose.waitUntil(WAIT_MS) { insideSafeDrawing(TestTags.CARD_NUMBER) }
        assertSheetInsideSafeDrawing()
    }

    @Test
    fun savesSheetScreenshotsWithKeyboardClosedAndOpen() {
        awaitSheet()
        compose.waitForIdle()
        captureScreenshot("sheet-keyboard-closed.png")
        openKeyboardOnCardNumber()
        captureScreenshot("sheet-keyboard-open.png")
    }

    @Test
    fun sheetStaysInsideSafeDrawingInLandscapeWithKeyboardOpen() {
        awaitSheet()
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(WAIT_MS) { refreshActivityIsLandscape() }
        awaitSheet()
        captureScreenshot("sheet-landscape-keyboard-closed.png")
        openKeyboardOnCardNumber()

        compose.waitUntil(WAIT_MS) { insideSafeDrawing(TestTags.CARD_NUMBER) }
        assertSheetInsideSafeDrawing()
        captureScreenshot("sheet-landscape-keyboard-open.png")
    }

    @OptIn(ExperimentalTestApi::class)
    private fun awaitSheet() {
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
    }

    private fun refreshActivityIsLandscape(): Boolean {
        scenario.onActivity { activity = it }
        return activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun assertSheetInsideSafeDrawing() {
        listOf(TestTags.AMOUNT, TestTags.CARD_NUMBER, TestTags.PAY_BUTTON).forEach { tag ->
            assertTrue("$tag inside safe drawing", insideSafeDrawing(tag))
        }
    }

    private fun openKeyboardOnCardNumber() {
        compose.waitForIdle()
        compose.onNodeWithTag(TestTags.CARD_NUMBER).performClick()
        scenario.onActivity { WindowInsetsControllerCompat(it.window, it.window.decorView).show(WindowInsetsCompat.Type.ime()) }
        awaitKeyboardSettled()
    }

    private fun awaitKeyboardSettled() {
        val deadline = System.currentTimeMillis() + WAIT_MS
        var previous = -1
        while (true) {
            compose.waitForIdle()
            val current = imeHeight()
            if (current > 0 && current == previous) return
            check(System.currentTimeMillis() < deadline) {
                "keyboard did not settle within $WAIT_MS ms: imeBottom=$current, " +
                    "cardNumberFocused=${cardNumberFocused()}, input_method=${inputMethodState()}"
            }
            previous = current
        }
    }

    private fun cardNumberFocused(): Boolean? =
        compose.onNodeWithTag(TestTags.CARD_NUMBER).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused)

    private fun inputMethodState(): List<String> =
        shell("dumpsys input_method").lines().filter { INPUT_METHOD_STATE.containsMatchIn(it) }

    private fun insideSafeDrawing(tag: String): Boolean {
        val window = compose.onRoot().fetchSemanticsNode().boundsInWindow
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        val safe = compose.runOnUiThread { safeDrawingPx() }
        return node.top >= window.top + safe.top && node.bottom <= window.bottom - safe.bottom
    }

    private fun safeDrawingPx(): Insets {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        return requireNotNull(insets).getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime()
        )
    }

    private fun imeHeight(): Int = compose.runOnUiThread {
        ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    }

    private fun captureScreenshot(name: String) {
        val shot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) {
            "uiAutomation.takeScreenshot() returned null on API ${Build.VERSION.SDK_INT}"
        }
        val context = InstrumentationRegistry.getInstrumentation().context
        val dir = checkNotNull(context.getExternalFilesDir(SCREENSHOT_DIR)) {
            "getExternalFilesDir($SCREENSHOT_DIR) returned null on API ${Build.VERSION.SDK_INT}"
        }
        dir.mkdirs()
        File(dir, name).outputStream().use { stream ->
            check(shot.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "PNG compression failed for $name" }
        }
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
