package com.paycross.sdk.internal.ui

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossContract
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.PayCrossResult
import com.paycross.sdk.Recovery
import com.paycross.sdk.TestCardPrefill
import com.paycross.sdk.internal.api.PayCrossApi
import com.paycross.sdk.internal.api.models.SaveCardConfig
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.api.models.SessionResponse
import com.paycross.sdk.internal.api.models.StatusResponse
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import com.paycross.sdk.internal.api.models.SubmitCardResponse
import com.paycross.sdk.internal.api.models.ThreeDsAction
import com.paycross.sdk.internal.repository.PaymentRepository
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList

private const val BLANK_PAGE = "data:text/html,%3Chtml%3E%3C%2Fhtml%3E"
private const val WAIT_MS = 20_000L

@RunWith(AndroidJUnit4::class)
class ThreeDsHostActivityTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    // fake unsigned JWT; gitleaks:allow
    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6NDEwMjQ0NDgwMH0.sig" // gitleaks:allow

    private val sessionGate = CompletableDeferred<Unit>()
    private var holdSession = false
    @Volatile
    private var threeDsStatus = "threeds_challenge"
    private lateinit var scenario: ActivityScenario<PaymentActivity>

    @Before
    fun setUp() {
        PayCross.init(
            environment = PayCrossEnvironment.STAGING,
            locale = "en",
            testCardPrefill = TestCardPrefill(
                cardholderName = "John Doe",
                pan = "4111111111111111",
                expireMonth = "12",
                expireYear = (Calendar.getInstance().get(Calendar.YEAR) + 3).toString(),
                cvv = "123"
            )
        )
        val fake = FakeApi()
        PaymentRepositoryOverride.create = { PaymentRepository(api = fake) }
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) scenario.close()
        PaymentRepositoryOverride.create = null
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun theSessionSpinnerIsNamedAndAnnouncedPolitely() {
        holdSession = true
        launch()
        compose.waitUntil(WAIT_MS) {
            compose.onAllNodes(hasContentDescription("Loading payment...")).fetchSemanticsNodes().isNotEmpty()
        }
        val config = compose.onAllNodes(hasContentDescription("Loading payment...")).fetchSemanticsNodes().single().config
        assertEquals(LiveRegionMode.Polite, config.getOrNull(SemanticsProperties.LiveRegion))
        compose.onNodeWithTag(TestTags.PAY_BUTTON).assertDoesNotExist()
        sessionGate.complete(Unit)
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        compose.onAllNodes(hasContentDescription("Loading payment...")).assertCountEquals(0)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun backOnTheSessionLoadCancelsWithNoTransactionId() {
        holdSession = true
        launchForResult()
        compose.waitUntil(WAIT_MS) {
            compose.onAllNodes(hasContentDescription("Loading payment...")).fetchSemanticsNodes().isNotEmpty()
        }
        pressSystemBack()
        compose.onNodeWithTag(TestTags.CANCEL_DIALOG).assertExists()
        compose.onNodeWithTag(TestTags.CANCEL_CONFIRM).performClick()
        compose.waitUntil(WAIT_MS) { scenario.state == Lifecycle.State.DESTROYED }
        scenario.result.resultData?.setExtrasClassLoader(PayCrossResult::class.java.classLoader)
        val result = PayCrossContract().parseResult(scenario.result.resultCode, scenario.result.resultData)
        assertEquals(PayCrossResult.Cancelled(transactionId = null), result)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun theChallengeReplacesTheFormAndNamesItsPane() {
        threeDsStatus = "threeds_challenge"
        launch()
        submit()
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.THREE_DS), WAIT_MS)
        val config = compose.onNodeWithTag(TestTags.THREE_DS).fetchSemanticsNode().config
        assertEquals("Card verification", config.getOrNull(SemanticsProperties.PaneTitle))
        compose.onNodeWithTag(TestTags.CARD_NUMBER).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.PAY_BUTTON).assertDoesNotExist()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun backOnTheChallengeCancelsWithTheTransactionId() {
        threeDsStatus = "threeds_challenge"
        launchForResult()
        submit()
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.THREE_DS), WAIT_MS)
        pressSystemBack()
        compose.onNodeWithTag(TestTags.CANCEL_DIALOG).assertExists()
        compose.onNodeWithTag(TestTags.CANCEL_CONFIRM).performClick()
        compose.waitUntil(WAIT_MS) { scenario.state == Lifecycle.State.DESTROYED }
        scenario.result.resultData?.setExtrasClassLoader(PayCrossResult::class.java.classLoader)
        val result = PayCrossContract().parseResult(scenario.result.resultCode, scenario.result.resultData)
        assertEquals(PayCrossResult.Cancelled(transactionId = "tx-1"), result)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun aSecondSheetForAnOpenSessionFailsAtOnce() {
        launchForResult()
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        val secondResults = CopyOnWriteArrayList<PayCrossResult>()
        lateinit var secondLauncher: ActivityResultLauncher<String>
        scenario.onActivity {
            secondLauncher = it.activityResultRegistry.register("second", PayCrossContract()) { r ->
                secondResults.add(r)
            }
            secondLauncher.launch(token)
        }
        compose.waitUntil(WAIT_MS) { secondResults.isNotEmpty() }
        assertEquals(
            PayCrossResult.Failure(transactionId = null, recovery = Recovery.CONTACT_SUPPORT),
            secondResults.single()
        )
        assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
        compose.waitUntilAtLeastOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        Thread.sleep(2_000)
        assertNotEquals(Lifecycle.State.DESTROYED, scenario.state)
        compose.onNodeWithTag(TestTags.PAY_BUTTON).assertExists()
        secondLauncher.unregister()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun aSecondSheetAfterTheFirstClosedOpensTheForm() {
        val first = ActivityScenario.launchActivityForResult<PaymentActivity>(
            PaymentActivity.newIntent(InstrumentationRegistry.getInstrumentation().targetContext, token)
        )
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        first.close()
        val second = ActivityScenario.launchActivityForResult<PaymentActivity>(
            PaymentActivity.newIntent(InstrumentationRegistry.getInstrumentation().targetContext, token)
        )
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        assertNotEquals(Lifecycle.State.DESTROYED, second.state)
        second.close()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun theFingerprintViewIsHiddenFromServicesInTheRealFlow() {
        threeDsStatus = "threeds_fingerprint"
        launch()
        submit()
        compose.waitUntil(WAIT_MS) { webViews().size == 1 }
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, fingerprintImportance())
        compose.onAllNodes(
            SemanticsMatcher("has pane title") {
                it.config.getOrNull(SemanticsProperties.PaneTitle) == "Card verification"
            }
        ).assertCountEquals(0)
        compose.onNodeWithTag(TestTags.THREE_DS).assertDoesNotExist()
        compose.onNodeWithTag(TestTags.LOADING).assertExists()
    }

    private fun launchForResult() {
        scenario = ActivityScenario.launchActivityForResult<PaymentActivity>(
            PaymentActivity.newIntent(InstrumentationRegistry.getInstrumentation().targetContext, token)
        )
    }

    private fun launch() {
        scenario = ActivityScenario.launch<PaymentActivity>(
            PaymentActivity.newIntent(InstrumentationRegistry.getInstrumentation().targetContext, token)
        )
    }

    @OptIn(ExperimentalTestApi::class)
    private fun submit() {
        compose.waitUntilExactlyOneExists(hasTestTag(TestTags.PAY_BUTTON), WAIT_MS)
        compose.onNodeWithTag(TestTags.PAY_BUTTON).performClick()
    }

    private fun webViews(): List<WebView> {
        var views: List<WebView> = emptyList()
        scenario.onActivity { views = allViews(it.window.decorView).filterIsInstance<WebView>() }
        return views
    }

    private fun fingerprintImportance(): Int {
        var importance = -1
        scenario.onActivity {
            importance = allViews(it.window.decorView).filterIsInstance<WebView>().single().importantForAccessibility
        }
        return importance
    }

    private fun allViews(view: View): List<View> {
        if (view !is ViewGroup) return listOf(view)
        return listOf(view) + (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) }
    }

    private fun sessionData() = SessionData(
        locale = null,
        returnUrl = null,
        successUrl = null,
        fieldGroups = emptyList(),
        merchantCountry = null,
        saveCardConfig = SaveCardConfig(usage = "optional"),
        savedCards = emptyList(),
        savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = false),
        wallets = null,
        accountFunding = null,
        googlePay = null
    )

    private inner class FakeApi : PayCrossApi {
        override suspend fun getSession(sessionId: String, authorization: String?): SessionResponse {
            if (holdSession) sessionGate.await()
            return SessionResponse("session-123", "open", null, sessionData())
        }

        override suspend fun submitCard(idempotencyKey: String, request: SubmitCardRequest): SubmitCardResponse =
            SubmitCardResponse(success = true, transactionId = "tx-1", cached = false, error = null, retryAfter = null)

        override suspend fun getStatus(transactionId: String): StatusResponse = StatusResponse(
            transactionId = "tx-1",
            status = threeDsStatus,
            amount = null,
            currency = null,
            action = ThreeDsAction(BLANK_PAGE, "GET", null),
            recovery = null
        )

        override suspend fun deleteSavedCard(authorization: String, uuid: String): Response<Unit> =
            throw UnsupportedOperationException()
    }
}
