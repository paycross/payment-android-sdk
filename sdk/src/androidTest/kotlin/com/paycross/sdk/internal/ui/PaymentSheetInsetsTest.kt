package com.paycross.sdk.internal.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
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
private const val SCREENSHOT_DIR = "paycross-shots"
private const val TAG = "PaymentSheetInsetsTest"

@RunWith(AndroidJUnit4::class)
class PaymentSheetInsetsTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6NDEwMjQ0NDgwMH0.sig" // fake unsigned JWT; gitleaks:allow

    private lateinit var scenario: ActivityScenario<PaymentActivity>
    private lateinit var activity: PaymentActivity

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
        scenario = ActivityScenario.launch<PaymentActivity>(PaymentActivity.newIntent(context, token))
        scenario.onActivity { activity = it }
    }

    @After
    fun tearDown() {
        scenario.close()
        PaymentRepositoryOverride.create = null
    }

    @Test
    fun sheetStaysInsideSafeDrawingWithKeyboardClosed() {
        awaitSheet()
        captureScreenshot("sheet-keyboard-closed.png")
        scrollSheetIntoView()
        assertSheetInsideSafeDrawing()
    }

    @Test
    fun sheetStaysInsideSafeDrawingInLandscapeWithKeyboardClosed() {
        awaitSheet()
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(WAIT_MS) { refreshActivityIsLandscape() }
        awaitSheet()
        closeKeyboard()
        awaitImeHidden()
        captureScreenshot("sheet-landscape-keyboard-closed.png")

        scrollSheetIntoView()
        runCatching { compose.waitUntil(WAIT_MS) { insideSafeDrawing(TestTags.CARD_NUMBER) } }
        assertSheetInsideSafeDrawing()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun awaitSheet() {
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
    }

    private fun refreshActivityIsLandscape(): Boolean {
        scenario.onActivity { activity = it }
        return activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun closeKeyboard() {
        scenario.onActivity {
            WindowInsetsControllerCompat(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
    }

    private fun awaitImeHidden() {
        val hidden = runCatching { compose.waitUntil(WAIT_MS) { imeInsets().bottom == 0 } }
        assertTrue("IME still shown after ${WAIT_MS}ms: ime=${imeInsets()}", hidden.isSuccess)
    }

    private fun imeInsets(): Insets = compose.runOnUiThread {
        ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.ime()) ?: Insets.NONE
    }

    private fun scrollSheetIntoView() {
        listOf(TestTags.AMOUNT, TestTags.CARD_NUMBER).forEach { tag ->
            compose.onNodeWithTag(tag).performScrollTo()
        }
        compose.waitForIdle()
    }

    private fun assertSheetInsideSafeDrawing() {
        listOf(TestTags.AMOUNT, TestTags.CARD_NUMBER, TestTags.PAY_BUTTON).forEach { tag ->
            assertTrue("$tag not laid out: ${boundsReport(tag)}", laidOut(tag))
            assertTrue("$tag inside safe drawing: ${boundsReport(tag)}", insideSafeDrawing(tag))
        }
    }

    private fun laidOut(tag: String): Boolean {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        return node.width > 0f && node.height > 0f
    }

    private fun insideSafeDrawing(tag: String): Boolean {
        val window = compose.onRoot().fetchSemanticsNode().boundsInWindow
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        val safe = compose.runOnUiThread { safeDrawingPx() }
        return node.top >= window.top + safe.top && node.bottom <= window.bottom - safe.bottom
    }

    private fun boundsReport(tag: String): String {
        val window = compose.onRoot().fetchSemanticsNode().boundsInWindow
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        return compose.runOnUiThread {
            val decor = activity.window.decorView
            val raw = requireNotNull(ViewCompat.getRootWindowInsets(decor))
            "element=$node root=$window decor=${decor.width}x${decor.height} safe=${safeDrawingPx()} " +
                "status=${raw.getInsets(WindowInsetsCompat.Type.statusBars())} " +
                "navigation=${raw.getInsets(WindowInsetsCompat.Type.navigationBars())} " +
                "cutout=${raw.getInsets(WindowInsetsCompat.Type.displayCutout())} " +
                "ime=${raw.getInsets(WindowInsetsCompat.Type.ime())}"
        }
    }

    private fun safeDrawingPx(): Insets {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        return requireNotNull(insets).getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime()
        )
    }

    private fun captureScreenshot(name: String) {
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        if (shot == null) {
            Log.w(TAG, "not saving $name: uiAutomation.takeScreenshot() returned null on API ${Build.VERSION.SDK_INT}")
            return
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
