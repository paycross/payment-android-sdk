package com.paycross.sdk.internal.ui

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.wallet.button.PayButton
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.R
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.ThreeDsAction
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.ui.components.SavedCardSelector
import com.paycross.sdk.internal.util.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

private const val BLANK_PAGE = "data:text/html,%3Chtml%3E%3C%2Fhtml%3E"

@RunWith(AndroidJUnit4::class)
class StatesAccessibilityTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val english: Resources =
        InstrumentationRegistry.getInstrumentation().targetContext.localizedResources(Locale.ENGLISH)
    private val french: Resources =
        InstrumentationRegistry.getInstrumentation().targetContext.localizedResources(Locale.FRENCH)
    private var resources by mutableStateOf(english)
    private var dialogCase by mutableStateOf(DialogCase.CANCEL)
    private var dialogAttempt by mutableStateOf(0)
    private var confirmed = 0

    private val claims = JwtClaims(
        sessionId = "session-123",
        merchantId = "merchant-456",
        customerId = "customer-1",
        brandingId = null,
        amount = 1234,
        currency = "EUR",
        expiresAt = null
    )

    private val visa = SavedCard(
        uuid = "card-1",
        maskedPan = "453201******0366",
        cardBrand = "visa",
        expireMonth = "12",
        expireYear = "2030",
        cardholderName = "JOHN DOE"
    )

    @Before
    fun setUp() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
    }

    @Test
    fun theCardVerificationPaneIsNamedInBothLanguages() {
        setContent {
            ThreeDsWebView(
                action = ThreeDsAction(url = BLANK_PAGE, method = "GET", data = null),
                onComplete = {},
                onError = {},
                modifier = Modifier.size(320.dp).testTag(TestTags.THREE_DS)
            )
        }
        assertPaneTitle("Card verification")
        resources = french
        compose.waitForIdle()
        assertPaneTitle("Vérification de la carte")
    }

    @Test
    fun aHiddenFingerprintViewLeavesTheAccessibilityTreeAndComesBackWhenShown() {
        var hidden by mutableStateOf(true)
        setContent {
            ThreeDsWebView(
                action = ThreeDsAction(url = BLANK_PAGE, method = "GET", data = null),
                onComplete = {},
                onError = {},
                hidden = hidden,
                modifier = Modifier.size(320.dp).testTag(TestTags.THREE_DS)
            )
        }
        compose.waitForIdle()
        val first = webViews().single()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, importance(first))
        compose.onAllNodes(hasPaneTitle("Card verification")).assertCountEquals(0)

        hidden = false
        compose.waitForIdle()
        val shown = webViews().single()
        assertSame(first, shown)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, importance(shown))
        compose.onAllNodes(hasPaneTitle("Card verification")).assertCountEquals(1)

        hidden = true
        compose.waitForIdle()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, importance(webViews().single()))
        compose.onAllNodes(hasPaneTitle("Card verification")).assertCountEquals(0)
    }

    @Test
    fun theProcessingOverlayIsOnePoliteAnnouncementInBothLanguages() {
        setContent { LoadingOverlay() }
        assertOverlayAnnouncedPolitely("Processing payment...")
        resources = french
        compose.waitForIdle()
        assertOverlayAnnouncedPolitely("Traitement du paiement...")
    }

    @Test
    fun theGooglePayButtonIsNamedByGoogleAndNotAgainByTheWrapper() {
        assumeGooglePlayServices()
        setContent {
            CardFormScreen(claims = claims, sessionData = null, googlePayAvailable = true, onSubmit = { _, _ -> })
        }
        compose.waitForIdle()
        val names = compose.runOnUiThread { payButtonNames() }
        assertTrue(names.any { it.contains("Google Pay") })
        assertNull(
            compose.onNodeWithTag(TestTags.WALLET_BUTTON).fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.ContentDescription)
        )
    }

    @Test
    fun theOrPayWithCardDividerReadsAsOneCaption() {
        assumeGooglePlayServices()
        setContent {
            CardFormScreen(claims = claims, sessionData = null, googlePayAvailable = true, onSubmit = { _, _ -> })
        }
        compose.waitForIdle()
        assertEquals(
            listOf("Or pay with card"),
            dividerText()
        )
        compose.onNodeWithTag(TestTags.WALLET_DIVIDER, useUnmergedTree = true).onChildren().assertCountEquals(1)
        resources = french
        compose.waitForIdle()
        assertEquals(listOf("Ou payer par carte"), dividerText())
    }

    @Test
    fun theErrorIconIsDecorativeAndTheBannerHasNoNameOfItsOwn() {
        setContent {
            CardFormScreen(
                claims = claims,
                sessionData = null,
                error = UiText.Resource(R.string.paycross_error_payment_failed),
                onSubmit = { _, _ -> }
            )
        }
        compose.waitForIdle()
        assertNull(
            compose.onNodeWithTag(TestTags.ERROR_BANNER_ICON, useUnmergedTree = true).fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.ContentDescription)
        )
        val banner = compose.onNodeWithTag(TestTags.ERROR_BANNER).fetchSemanticsNode().config
        assertNull(banner.getOrNull(SemanticsProperties.ContentDescription))
        assertTrue(
            banner.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                ?.contains("Payment failed. Please try again.") == true
        )
    }

    @Test
    fun bothDialogsNameTheirPaneAndTheirTwoButtons() {
        setContent { DialogUnderTest() }
        for (case in DialogCase.entries) {
            showDialog(case)
            val config = compose.onNodeWithTag(case.dialogTag).fetchSemanticsNode().config
            assertEquals(english.getString(case.title), config.getOrNull(SemanticsProperties.PaneTitle))
            assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
            compose.onNodeWithTag(case.confirmTag).assertHasClickAction()
                .assertTextEquals(english.getString(case.confirm))
            compose.onNodeWithTag(case.dismissTag).assertHasClickAction()
                .assertTextEquals(english.getString(case.dismiss))
        }
    }

    @Test
    fun backAndTheDismissButtonCloseEachDialogWithoutConfirming() {
        setContent { DialogUnderTest() }
        for (case in DialogCase.entries) {
            for (close in Close.entries) {
                showDialog(case)
                when (close) {
                    Close.BACK -> Espresso.pressBack()
                    Close.DISMISS -> compose.onNodeWithTag(case.dismissTag).performClick()
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag(case.dialogTag).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(0, confirmed)
            }
        }
    }

    private fun setContent(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalPayCrossResources provides resources, content = content)
        }
    }

    @Composable
    private fun DialogUnderTest() {
        key(dialogCase, dialogAttempt) {
            when (dialogCase) {
                DialogCase.CANCEL -> {
                    var shown by remember { mutableStateOf(true) }
                    if (shown) {
                        CancelConfirmationDialog(onConfirm = { confirmed++ }, onDismiss = { shown = false })
                    }
                }
                DialogCase.REMOVE -> SavedCardSelector(
                    savedCards = listOf(visa),
                    selectedCard = null,
                    allowRemoval = true,
                    onCardSelected = {},
                    onCardRemoved = { confirmed++ }
                )
            }
        }
    }

    private fun showDialog(case: DialogCase) {
        dialogCase = case
        dialogAttempt++
        compose.waitForIdle()
        if (case == DialogCase.REMOVE) {
            compose.onNodeWithTag(TestTags.savedCardDelete("card-1")).performClick()
            compose.waitForIdle()
        }
    }

    private fun assertPaneTitle(title: String) {
        val config = compose.onNodeWithTag(TestTags.THREE_DS).fetchSemanticsNode().config
        assertEquals(title, config.getOrNull(SemanticsProperties.PaneTitle))
        assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
    }

    private fun assertOverlayAnnouncedPolitely(text: String) {
        val config = compose.onNodeWithTag(TestTags.LOADING).fetchSemanticsNode().config
        assertEquals(listOf(text), config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(LiveRegionMode.Polite, config.getOrNull(SemanticsProperties.LiveRegion))
    }

    private fun dividerText(): List<String>? =
        compose.onNodeWithTag(TestTags.WALLET_DIVIDER).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text)?.map { it.text }

    private fun payButtonNames(): List<String> = allViews(compose.activity.window.decorView)
        .filterIsInstance<PayButton>()
        .flatMap { allViews(it) }
        .flatMap { view ->
            val info = view.createAccessibilityNodeInfo()
            listOfNotNull(info.contentDescription?.toString(), info.text?.toString())
        }

    private fun webViews(): List<WebView> {
        var views: List<WebView> = emptyList()
        compose.runOnUiThread { views = allViews(compose.activity.window.decorView).filterIsInstance<WebView>() }
        return views
    }

    private fun importance(view: View): Int = compose.runOnUiThread { view.importantForAccessibility }

    private fun allViews(view: View): List<View> {
        if (view !is ViewGroup) return listOf(view)
        return listOf(view) + (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) }
    }

    private fun hasPaneTitle(title: String) = SemanticsMatcher("has pane title $title") {
        it.config.getOrNull(SemanticsProperties.PaneTitle) == title
    }

    private fun assumeGooglePlayServices() {
        val gmsAvailable = GoogleApiAvailability.getInstance()
            .isGooglePlayServicesAvailable(InstrumentationRegistry.getInstrumentation().targetContext)
        assumeTrue(gmsAvailable == ConnectionResult.SUCCESS)
    }

    private enum class DialogCase(
        val dialogTag: String,
        val confirmTag: String,
        val dismissTag: String,
        val title: Int,
        val confirm: Int,
        val dismiss: Int
    ) {
        CANCEL(
            TestTags.CANCEL_DIALOG,
            TestTags.CANCEL_CONFIRM,
            TestTags.CANCEL_DISMISS,
            R.string.paycross_cancel_payment_title,
            R.string.paycross_cancel_payment_yes,
            R.string.paycross_cancel_payment_continue
        ),
        REMOVE(
            TestTags.REMOVE_DIALOG,
            TestTags.REMOVE_CONFIRM,
            TestTags.REMOVE_DISMISS,
            R.string.paycross_remove_card_title,
            R.string.paycross_remove_card_confirm,
            R.string.paycross_remove_card_keep
        )
    }

    private enum class Close { BACK, DISMISS }
}
