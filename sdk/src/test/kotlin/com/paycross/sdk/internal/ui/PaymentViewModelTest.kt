package com.paycross.sdk.internal.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.paycross.sdk.PayCrossFailedAttempt
import com.paycross.sdk.PayCrossResult
import com.paycross.sdk.PendingReason
import com.paycross.sdk.R
import com.paycross.sdk.Recovery
import com.paycross.sdk.internal.api.models.BrowserInfo
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.api.models.SessionResponse
import com.paycross.sdk.internal.api.models.StatusResponse
import com.paycross.sdk.internal.api.models.WalletsAvailability
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import com.paycross.sdk.internal.api.models.SubmitCardResponse
import com.paycross.sdk.internal.api.models.ThreeDsAction
import com.paycross.sdk.internal.repository.PaymentRepository
import com.paycross.sdk.internal.repository.RemoveSavedCardResult
import com.paycross.sdk.internal.util.UiText
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class PaymentViewModelTest {

    // Payload: {"sub":"session-123","merchant":"merchant-456","amount":9999,"currency":"EUR","exp":4102444800}
    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6NDEwMjQ0NDgwMH0.sig" // gitleaks:allow

    // Payload: {..., "exp": 1800}
    private val shortLivedToken = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6MTgwMH0.sig" // gitleaks:allow

    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<PaymentRepository>()
    private val context = mockk<Context>(relaxed = true)

    private fun TestScope.viewModel(
        clock: () -> Long = virtualClock(),
        onFailedAttempt: (PayCrossFailedAttempt) -> Unit = {}
    ) = PaymentViewModel(
        savedStateHandle = SavedStateHandle(),
        repository = repository,
        dispatcher = dispatcher,
        browserInfoProvider = { browserInfo() },
        clock = clock,
        onFailedAttempt = onFailedAttempt
    )

    private fun TestScope.viewModelIn(store: ViewModelStore): PaymentViewModel =
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = modelClass.cast(viewModel())
            }
        ).get(PaymentViewModel::class.java)

    private fun TestScope.virtualClock(): () -> Long = { testScheduler.currentTime }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `open session with latest transaction resumes polling`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-1")
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Success
        assertEquals("tx-1", result.transactionId)
        assertEquals(9999, result.amount)
    }

    @Test
    fun `a payment in flight resumes with the loader on after process death`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-60") } returns
            StatusResponse("tx-60", "processing", null, null, null, null)

        val vm = PaymentViewModel(
            savedStateHandle = SavedStateHandle(mapOf("transaction_id" to "tx-60")),
            repository = repository,
            dispatcher = dispatcher,
            browserInfoProvider = { browserInfo() },
            clock = virtualClock()
        )
        vm.initialize(token)
        dispatcher.scheduler.runCurrent()

        assertTrue(vm.uiState.value.isLoading)
        coVerify { repository.getStatus("tx-60") }
    }

    @Test
    fun `expired session fails with restart`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "expired", latestTransactionId = null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.RESTART, result.recovery)
    }

    @Test
    fun `poll tolerates early 404 and completes on success`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-2", null, null, null)
        coEvery { repository.getStatus("tx-2") } throws httpException(404) andThenThrows
            httpException(404) andThen StatusResponse("tx-2", "success", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Success
        assertEquals("tx-2", result.transactionId)
        assertEquals(9999, result.amount)
        assertEquals("EUR", result.currency)
    }

    @Test
    fun `poll survives an unexpected exception and completes on success`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-2", null, null, null)
        coEvery { repository.getStatus("tx-2") } throws RuntimeException("unexpected") andThen
            StatusResponse("tx-2", "success", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Success
        assertEquals("tx-2", result.transactionId)
        assertEquals(9999, result.amount)
    }

    @Test
    fun `unknown recovery fails closed and keeps what the server said`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-3", null, null, null)
        coEvery { repository.getStatus("tx-3") } returns
            StatusResponse("tx-3", "failed", null, null, null, "brand_new_value")

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.UNRECOGNIZED, result.recovery)
        assertFalse(result.recovery.isRetryable)
        assertEquals("brand_new_value", result.recoveryRaw)
    }

    @Test
    fun `a server-sent verify_before_retry is pending, not a decline`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-31", null, null, null)
        coEvery { repository.getStatus("tx-31") } returns
            StatusResponse("tx-31", "failed", null, null, null, "verify_before_retry")

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Pending
        assertEquals(PendingReason.SERVER_VERIFY, result.reason)
        assertEquals("tx-31", result.transactionId)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `a recognised recovery keeps the server's value too`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-30", null, null, null)
        coEvery { repository.getStatus("tx-30") } returns
            StatusResponse("tx-30", "failed", null, null, null, "do_not_retry")

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.DO_NOT_RETRY, result.recovery)
        assertEquals("do_not_retry", result.recoveryRaw)
    }

    @Test
    fun `a failure the SDK raised itself carries no server value`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "expired", latestTransactionId = null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.RESTART, result.recovery)
        assertNull(result.recoveryRaw)
    }

    @Test
    fun `a poll that runs out of time never claims the payment can be retried`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-8", null, null, null)
        coEvery { repository.getStatus("tx-8") } throws IOException("network is unreachable")

        val vm = viewModel(clock = virtualClock())
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Pending
        assertEquals(PendingReason.POLL_TIMEOUT, result.reason)
        assertEquals("tx-8", result.transactionId)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `a poll that runs out of time behind a throttling gateway says the same`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-9", null, null, null)
        coEvery { repository.getStatus("tx-9") } throws httpException(429)

        val vm = viewModel(clock = virtualClock())
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Pending
        assertEquals(PendingReason.POLL_TIMEOUT, result.reason)
        assertEquals("tx-9", result.transactionId)
    }

    @Test
    fun `retry_after resubmits the same request with the same idempotency key`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)

        val keys = mutableListOf<String>()
        val requests = mutableListOf<SubmitCardRequest>()
        coEvery { repository.submitCard(capture(keys), capture(requests)) } returns
            SubmitCardResponse(null, null, null, "Request already processing", 1) andThen
            SubmitCardResponse(true, "tx-4", true, null, null)
        coEvery { repository.getStatus("tx-4") } returns
            StatusResponse("tx-4", "success", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(
            context,
            newCard(),
            mapOf("billing_address" to mapOf("country" to "DE"))
        )
        advanceUntilIdle()

        assertEquals(2, keys.size)
        assertEquals(keys[0], keys[1])

        val request = requests.first()
        assertEquals(token, request.session)
        assertEquals("card", request.paymentMethod)
        assertEquals("4111111111111111", request.card?.pan)
        assertEquals("ua", request.browserInfo.userAgent)
        assertEquals(mapOf("billing_address" to mapOf("country" to "DE")), request.fieldGroups)
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `a Pay that got no response reuses its idempotency key`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)

        val keys = mutableListOf<String>()
        coEvery { repository.submitCard(capture(keys), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-70", null, null, null)
        coEvery { repository.getStatus("tx-70") } returns
            StatusResponse("tx-70", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.error)

        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        assertEquals(2, keys.size)
        assertEquals(keys[0], keys[1])
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `a Pay after a server decline gets a new idempotency key`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)

        val keys = mutableListOf<String>()
        coEvery { repository.submitCard(capture(keys), any()) } returns
            SubmitCardResponse(false, null, null, "declined", null) andThen
            SubmitCardResponse(true, "tx-71", null, null, null)
        coEvery { repository.getStatus("tx-71") } returns
            StatusResponse("tx-71", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.error)

        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        assertEquals(2, keys.size)
        assertNotEquals(keys[0], keys[1])
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `retryable failure re-arms the form instead of finishing`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-6", null, null, null)
        coEvery { repository.getStatus("tx-6") } returns
            StatusResponse("tx-6", "failed", null, null, null, "change_method")

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(vm.uiState.value.result)
        assertNotNull(vm.uiState.value.error)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `a form re-armed by a decline does not outlive the session`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-7", null, null, null)
        coEvery { repository.getStatus("tx-7") } returns
            StatusResponse("tx-7", "failed", null, null, null, "change_method")

        val vm = viewModel(clock = virtualClock())
        vm.initialize(shortLivedToken)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(vm.uiState.value.result)
        assertNotNull(vm.uiState.value.error)

        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.RESTART, result.recovery)
        assertFalse(result.recovery.isRetryable)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `an untouched form does not outlive the session either`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)

        val vm = viewModel(clock = virtualClock())
        vm.initialize(shortLivedToken)
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(vm.uiState.value.result)

        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Failure
        assertEquals(Recovery.RESTART, result.recovery)
    }

    @Test
    fun `expiry does not cut in over a payment the poll has already resolved`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-10", null, null, null)
        coEvery { repository.getStatus("tx-10") } returns
            StatusResponse("tx-10", "success", 9999, "EUR", null, null)

        val vm = viewModel(clock = virtualClock())
        vm.initialize(shortLivedToken)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Success
        assertEquals("tx-10", result.transactionId)
    }

    @Test
    fun `the last transaction is remembered once a submit starts polling`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-20", null, null, null)
        coEvery { repository.getStatus("tx-20") } returns
            StatusResponse("tx-20", "threeds_challenge", null, null, challengeAction(), null) andThen
            StatusResponse("tx-20", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()

        assertNotNull(vm.uiState.value.threeDs)
        assertEquals("tx-20", vm.lastTransactionId)

        advanceUntilIdle()
    }

    @Test
    fun `the last transaction outlives the re-arm after a retryable decline`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-21", null, null, null)
        coEvery { repository.getStatus("tx-21") } returns
            StatusResponse("tx-21", "failed", null, null, null, "change_method")

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(vm.uiState.value.result)
        assertEquals("tx-21", vm.lastTransactionId)
    }

    @Test
    fun `a session resumed without a submit still remembers its transaction`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-22")
        coEvery { repository.getStatus("tx-22") } returns
            StatusResponse("tx-22", "threeds_challenge", null, null, challengeAction(), null) andThen
            StatusResponse("tx-22", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()

        assertEquals("tx-22", vm.lastTransactionId)

        advanceUntilIdle()
    }

    @Test
    fun `nothing is remembered before a transaction exists`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(vm.lastTransactionId)
    }

    @Test
    fun `fingerprint action surfaces once as hidden step`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-5", null, null, null)

        val action = ThreeDsAction("https://acs.bank.com/3ds/method", "POST", mapOf("threeDSMethodData" to "abc"))
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "threeds_fingerprint", null, null, action, null) andThen
            StatusResponse("tx-5", "threeds_fingerprint", null, null, action, null) andThen
            StatusResponse("tx-5", "success", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())

        dispatcher.scheduler.advanceTimeBy(1500)
        dispatcher.scheduler.runCurrent()
        val threeDs = vm.uiState.value.threeDs
        assertNotNull(threeDs)
        assertFalse(threeDs!!.isChallenge)

        vm.clearThreeDs()
        dispatcher.scheduler.advanceTimeBy(2500)
        dispatcher.scheduler.runCurrent()
        assertNull(vm.uiState.value.threeDs)

        advanceUntilIdle()
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `google pay readiness needs device support and session gates together`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        vm.onGooglePayReadiness(deviceReady = true)
        assertTrue(vm.uiState.value.googlePayAvailable)

        vm.onGooglePayReadiness(deviceReady = false)
        assertFalse(vm.uiState.value.googlePayAvailable)
    }

    @Test
    fun `google pay shows on account funding sessions`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true, accountFunding = true))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        vm.onGooglePayReadiness(deviceReady = true)
        assertTrue(vm.uiState.value.googlePayAvailable)
    }

    @Test
    fun `google pay shows for sessions without a wallets block`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = null))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        vm.onGooglePayReadiness(deviceReady = true)
        assertTrue(vm.uiState.value.googlePayAvailable)
    }

    @Test
    fun `google pay submit sends the wallet token with stashed field groups and no card`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(sessionData(googlePay = true))
            val requestSlot = slot<SubmitCardRequest>()
            coEvery { repository.submitCard(any(), capture(requestSlot)) } returns
                SubmitCardResponse(true, "tx-9", null, null, null)
            coEvery { repository.getStatus("tx-9") } returns
                StatusResponse("tx-9", "success", 9999, "EUR", null, null)

            val vm = viewModel()
            vm.initialize(token)
            advanceUntilIdle()

            vm.onGooglePaySheetOpened(mapOf("billing_address" to mapOf("country" to "US")))
            vm.submitGooglePay(context, paymentDataJson)
            advanceUntilIdle()

            val request = requestSlot.captured
            assertEquals("google_pay", request.paymentMethod)
            assertNull(request.card)
            assertEquals("google_pay", request.walletToken?.type)
            val data = request.walletToken?.data as com.google.gson.JsonObject
            assertEquals(
                """{"signature":"MEQ==","protocolVersion":"ECv2","signedMessage":"{}"}""",
                data.getAsJsonObject("tokenizationData").get("token").asString
            )
            assertEquals(mapOf("billing_address" to mapOf("country" to "US")), request.fieldGroups)
            assertTrue(vm.uiState.value.result is PayCrossResult.Success)
        }

    @Test
    fun `google pay submit with malformed payment data re-arms the form`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        vm.submitGooglePay(context, "not json")
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(resource(R.string.paycross_error_payment_failed), vm.uiState.value.error)
        assertFalse(vm.uiState.value.isLoading)
        assertNull(vm.uiState.value.result)
        coVerify(exactly = 0) { repository.submitCard(any(), any()) }
    }

    @Test
    fun `google pay sheet failure re-arms the form with the generic copy`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        vm.onGooglePayFailed()

        assertEquals(resource(R.string.paycross_error_payment_failed), vm.uiState.value.error)
        assertNull(vm.uiState.value.result)
    }

    @Test
    fun `preselect selects the first saved card`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1"), savedCard("card-2")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = false, preselect = true)
            )
        )

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        assertEquals("card-1", vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `expired saved cards are neither listed nor preselected`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(
                    savedCard("expired-short").copy(expireMonth = "12", expireYear = "26"),
                    savedCard("expired-long").copy(expireMonth = "12", expireYear = "2026"),
                    savedCard("card-2")
                ),
                savedCardsConfig = SavedCardsConfig(allowRemoval = false, preselect = true)
            )
        )

        val vm = viewModel(clock = { 1_800_000_000_000L })
        vm.initialize(token)
        advanceUntilIdle()

        assertEquals(listOf("card-2"), vm.uiState.value.sessionData?.savedCards?.map { it.uuid })
        assertEquals("card-2", vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `no preselect leaves the form on a new card`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = false)
            )
        )

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        assertNull(vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `absent saved_cards_config never preselects`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(savedCards = listOf(savedCard("card-1"))))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        assertNull(vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `removing a card drops it from the list and clears the selection`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns sessionResponse(
                sessionData(
                    savedCards = listOf(savedCard("card-1"), savedCard("card-2")),
                    savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
                )
            )
            coEvery { repository.removeSavedCard("card-1", any()) } returns
                RemoveSavedCardResult.Removed

            val vm = viewModel()
            vm.initialize(token)
            advanceUntilIdle()
            vm.removeSavedCard("card-1")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf("card-2"), state.sessionData?.savedCards?.map { it.uuid })
            assertNull(state.selectedSavedCardUuid)
            assertNull(state.error)
        }

    @Test
    fun `removing an unselected card keeps the selection`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1"), savedCard("card-2")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
            )
        )
        coEvery { repository.removeSavedCard("card-2", any()) } returns
            RemoveSavedCardResult.Removed

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.removeSavedCard("card-2")
        advanceUntilIdle()

        assertEquals("card-1", vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `a failed removal keeps the card and shows the banner`() = runTest(dispatcher.scheduler) {
        val outcomes = listOf(
            RemoveSavedCardResult.Unauthorized,
            RemoveSavedCardResult.Failed
        )

        for (outcome in outcomes) {
            coEvery { repository.getSession(any(), any()) } returns sessionResponse(
                sessionData(
                    savedCards = listOf(savedCard("card-1")),
                    savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
                )
            )
            coEvery { repository.removeSavedCard("card-1", any()) } returns outcome

            val vm = viewModel()
            vm.initialize(token)
            // WHY: advanceUntilIdle jumps the shared clock to the token's exp, so the next pass sees the token as expired
            dispatcher.scheduler.runCurrent()
            vm.removeSavedCard("card-1")
            dispatcher.scheduler.runCurrent()

            val state = vm.uiState.value
            assertEquals(listOf("card-1"), state.sessionData?.savedCards?.map { it.uuid })
            assertEquals("card-1", state.selectedSavedCardUuid)
            assertEquals(resource(R.string.paycross_remove_card_failed), state.error)
        }
    }

    @Test
    fun `a not-found removal drops the card without a banner`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1"), savedCard("card-2")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
            )
        )
        coEvery { repository.removeSavedCard("card-1", any()) } returns
            RemoveSavedCardResult.NotFound

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.removeSavedCard("card-1")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf("card-2"), state.sessionData?.savedCards?.map { it.uuid })
        assertNull(state.selectedSavedCardUuid)
        assertNull(state.error)
    }

    @Test
    fun `a removal is refused while a payment is in flight`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
            )
        )
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-1", null, null, null)
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "processing", null, null, null, null) andThen
            StatusResponse("tx-1", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(500)

        assertTrue(vm.uiState.value.isLoading)
        vm.removeSavedCard("card-1")
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.removeSavedCard(any(), any()) }
        assertEquals(listOf("card-1"), vm.uiState.value.sessionData?.savedCards?.map { it.uuid })
    }

    @Test
    fun `a saved card cannot be selected while a payment is in flight`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns sessionResponse(
            sessionData(
                savedCards = listOf(savedCard("card-1"), savedCard("card-2")),
                savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = true)
            )
        )
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-61", null, null, null)
        coEvery { repository.getStatus("tx-61") } returns
            StatusResponse("tx-61", "processing", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        vm.selectSavedCard("card-1")
        vm.submitCard(context, newCard(), emptyMap())
        dispatcher.scheduler.runCurrent()

        assertTrue(vm.uiState.value.isLoading)
        vm.selectSavedCard("card-2")

        assertEquals("card-1", vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `a second submit while one is in flight is ignored`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-9", null, null, null)
        coEvery { repository.getStatus("tx-9") } returns
            StatusResponse("tx-9", "success", 9999, "EUR", null, null)

        val cardSubmit: (PaymentViewModel) -> Unit = { it.submitCard(context, newCard(), emptyMap()) }
        val savedCardSubmit: (PaymentViewModel) -> Unit = {
            it.submitCard(context, newCard().copy(savedUuid = "card-1"), emptyMap())
        }
        val googlePaySubmit: (PaymentViewModel) -> Unit = { it.submitGooglePay(context, paymentDataJson) }
        val pairs = listOf(
            cardSubmit to cardSubmit,
            cardSubmit to savedCardSubmit,
            cardSubmit to googlePaySubmit,
            googlePaySubmit to cardSubmit,
        )
        for ((first, second) in pairs) {
            clearMocks(repository, answers = false)
            val vm = viewModel()
            vm.initialize(token)
            advanceUntilIdle()

            first(vm)
            second(vm)
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.submitCard(any(), any()) }
            assertTrue(vm.uiState.value.result is PayCrossResult.Success)
        }
    }

    @Test
    fun `a submit during a resumed poll is ignored`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-50")
        coEvery { repository.getStatus("tx-50") } returns
            StatusResponse("tx-50", "processing", null, null, null, null) andThen
            StatusResponse("tx-50", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        dispatcher.scheduler.runCurrent()
        val resumed = vm.uiState.value

        vm.submitCard(context, newCard(), emptyMap())
        dispatcher.scheduler.runCurrent()

        coVerify(exactly = 0) { repository.submitCard(any(), any()) }
        assertEquals(resumed, vm.uiState.value)

        advanceUntilIdle()
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `a failed submit can be sent again`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))
        coEvery { repository.submitCard(any(), any()) } throws IOException("down")
        coEvery { repository.getStatus("tx-30") } returns
            StatusResponse("tx-30", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.error)
        assertFalse(vm.uiState.value.isLoading)

        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-30", null, null, null)
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        coVerify(exactly = 2) { repository.submitCard(any(), any()) }
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `challenge load failure ends the flow with Pending and stops polling`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-40")
        coEvery { repository.getStatus("tx-40") } returns
            StatusResponse("tx-40", "threeds_challenge", null, null, challengeAction(), null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)

        vm.onThreeDsLoadFailed()
        dispatcher.scheduler.runCurrent()

        assertEquals(PayCrossResult.Pending("tx-40", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
        assertNull(vm.uiState.value.threeDs)
        assertFalse(vm.uiState.value.isLoading)

        advanceTimeBy(FORM_SETTLE_MS)
        coVerify(exactly = 3) { repository.getStatus("tx-40") }
    }

    @Test
    fun `the final status check decides before Pending`() = runTest(dispatcher.scheduler) {
        val success = finishChallengeWith(StatusResponse("tx-41", "success", 9999, "EUR", null, null))
        assertEquals(9999L, (success.uiState.value.result as PayCrossResult.Success).amount)
        assertFalse(success.uiState.value.isLoading)

        val retry = finishChallengeWith(StatusResponse("tx-41", "failed", null, null, null, "retry"))
        assertNull(retry.uiState.value.result)
        assertNotNull(retry.uiState.value.error)
        assertNull(retry.uiState.value.threeDs)
        assertFalse(retry.uiState.value.isLoading)
    }

    @Test
    fun `a runtime failure on the final status check ends Pending and re-enables the pay button`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = "tx-42")
            coEvery { repository.getStatus("tx-42") } returns
                StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null) andThenThrows
                RuntimeException("boom")

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FIRST_POLL_MS)
            dispatcher.scheduler.runCurrent()

            vm.onThreeDsLoadFailed()
            dispatcher.scheduler.runCurrent()

            assertEquals(PayCrossResult.Pending("tx-42", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun `a backend success during a failed 3DS load outranks the local fallback`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-50")
        lateinit var vm: PaymentViewModel
        val polls = AtomicInteger()
        coEvery { repository.getStatus("tx-50") } coAnswers {
            when (polls.incrementAndGet()) {
                1 -> StatusResponse("tx-50", "threeds_challenge", null, null, challengeAction(), null)
                2 -> {
                    vm.onThreeDsLoadFailed()
                    StatusResponse("tx-50", "success", 9999, "EUR", null, null)
                }
                else -> throw IOException("down")
            }
        }

        vm = viewModel()
        val results = mutableListOf<PayCrossResult>()
        backgroundScope.launch { vm.uiState.map { it.result }.filterNotNull().collect { results += it } }
        dispatcher.scheduler.runCurrent()
        vm.initialize(token)
        advanceUntilIdle()

        assertEquals(1, results.size)
        assertEquals(9999L, (results.single() as PayCrossResult.Success).amount)
    }

    private fun TestScope.finishChallengeWith(finalStatus: StatusResponse): PaymentViewModel {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-41")
        coEvery { repository.getStatus("tx-41") } returns
            StatusResponse("tx-41", "threeds_challenge", null, null, challengeAction(), null) andThen
            finalStatus

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(500)
        testScheduler.runCurrent()

        vm.onThreeDsLoadFailed()
        testScheduler.runCurrent()
        return vm
    }

    @Test
    fun `fingerprint load failure keeps the flow going`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        val action = ThreeDsAction("https://acs.bank.com/3ds/method", "POST", mapOf("threeDSMethodData" to "abc"))
        coEvery { repository.getStatus("tx-42") } returns
            StatusResponse("tx-42", "threeds_fingerprint", null, null, action, null) andThen
            StatusResponse("tx-42", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == false)

        vm.onThreeDsLoadFailed()
        dispatcher.scheduler.runCurrent()
        assertNull(vm.uiState.value.threeDs)
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)

        advanceTimeBy(2_500)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.result is PayCrossResult.Success)
    }

    @Test
    fun `a 3DS device-check load failure requests the status at once`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-44")
        val action = ThreeDsAction("https://acs.bank.com/3ds/method", "POST", mapOf("threeDSMethodData" to "abc"))
        coEvery { repository.getStatus("tx-44") } returns
            StatusResponse("tx-44", "threeds_fingerprint", null, null, action, null) andThen
            StatusResponse("tx-44", "processing", null, null, null, null)

        val vm = viewModel()
        vm.initialize(token)
        dispatcher.scheduler.runCurrent()
        assertNotNull(vm.uiState.value.threeDs)

        vm.onThreeDsLoadFailed()
        dispatcher.scheduler.runCurrent()

        assertNull(vm.uiState.value.threeDs)
        coVerify(exactly = 2) { repository.getStatus("tx-44") }
    }

    @Test
    fun `status polling runs every second for 15 seconds then every two seconds`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-50", null, null, null)
        val polls = mutableListOf<Long>()
        coEvery { repository.getStatus("tx-50") } answers {
            polls += testScheduler.currentTime
            StatusResponse("tx-50", "processing", null, null, null, null)
        }

        val vm = viewModel()
        vm.initialize(token)
        dispatcher.scheduler.runCurrent()
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(18_000)

        assertEquals(List(15) { 1_000L } + 2_000L, polls.zipWithNext { a, b -> b - a })
    }

    @Test
    fun `a second confirm for the same card is ignored until the first returns`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns sessionResponse(
                sessionData(
                    savedCards = listOf(savedCard("card-1")),
                    savedCardsConfig = SavedCardsConfig(allowRemoval = true, preselect = false)
                )
            )
            coEvery { repository.removeSavedCard("card-1", any()) } returns
                RemoveSavedCardResult.Failed

            val vm = viewModel()
            vm.initialize(token)
            advanceUntilIdle()

            vm.removeSavedCard("card-1")
            vm.removeSavedCard("card-1")
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.removeSavedCard("card-1", any()) }

            vm.removeSavedCard("card-1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.removeSavedCard("card-1", any()) }
        }

    @Test
    fun `selecting a card records it on the state`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(savedCards = listOf(savedCard("card-1"))))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        vm.selectSavedCard("card-1")
        assertEquals("card-1", vm.uiState.value.selectedSavedCardUuid)

        vm.selectSavedCard(null)
        assertNull(vm.uiState.value.selectedSavedCardUuid)
    }

    @Test
    fun `success carries the saved card token`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-9")
        coEvery { repository.getStatus("tx-9") } returns
            StatusResponse("tx-9", "success", 9999, "EUR", null, null, savedToken = "tok_abc123")

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        val result = vm.uiState.value.result as PayCrossResult.Success
        assertEquals("tok_abc123", result.savedCardToken)
    }

    @Test
    fun `success without a saved card token leaves it null`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-10")
        coEvery { repository.getStatus("tx-10") } returns
            StatusResponse("tx-10", "success", 9999, "EUR", null, null)

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        assertNull((vm.uiState.value.result as PayCrossResult.Success).savedCardToken)
    }

    @Test
    fun `an unparseable token names the invalid-token string`() = runTest(dispatcher.scheduler) {
        val vm = viewModel()
        vm.initialize("not-a-jwt")
        advanceUntilIdle()

        assertEquals(resource(R.string.paycross_error_invalid_token), vm.uiState.value.error)
        assertEquals(Recovery.RESTART, (vm.uiState.value.result as PayCrossResult.Failure).recovery)
    }

    @Test
    fun `a token already past its exp shows no error`() =
        runTest(dispatcher.scheduler) {
            val vm = viewModel(clock = { 4_000_000L })
            vm.initialize(shortLivedToken)
            advanceUntilIdle()

            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun `a network failure on submit names the network string`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down")

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(resource(R.string.paycross_error_network), vm.uiState.value.error)
    }

    @Test
    fun `an http failure on submit names the submission-failed string`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            coEvery { repository.submitCard(any(), any()) } throws httpException(500)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(
                resource(R.string.paycross_error_submission_failed),
                vm.uiState.value.error
            )
        }

    @Test
    fun `a runtime failure on submit names the submission-failed string and re-enables the pay button`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            coEvery { repository.submitCard(any(), any()) } throws RuntimeException("boom")

            val store = ViewModelStore()
            val vm = viewModelIn(store)
            try {
                vm.initialize(token)
                advanceTimeBy(FORM_SETTLE_MS)
                vm.submitCard(context, newCard(), emptyMap())
                advanceTimeBy(FORM_SETTLE_MS)

                assertEquals(resource(R.string.paycross_error_submission_failed), vm.uiState.value.error)
                assertFalse(vm.uiState.value.isLoading)
            } finally {
                // WHY: a stuck loading state keeps the expiry watcher polling in virtual time
                store.clear()
            }
        }

    @Test
    fun `a rejected submit shows the server's own sentence untranslated`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            coEvery { repository.submitCard(any(), any()) } returns
                SubmitCardResponse(false, null, null, "Carte refusée par l'émetteur", null)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(UiText.Raw("Carte refusée par l'émetteur"), vm.uiState.value.error)
        }

    @Test
    fun `a rejected submit with no server sentence falls back to the string`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            coEvery { repository.submitCard(any(), any()) } returns
                SubmitCardResponse(false, null, null, null, null)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(
                resource(R.string.paycross_error_submission_failed),
                vm.uiState.value.error
            )
        }

    @Test
    fun `the card entry survives the 3DS challenge but no card data or token reaches saved state`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        coEvery { repository.getStatus("tx-42") } returns
            StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null)
        val savedState = SavedStateHandle()
        val entry = CardEntry(number = "4111111111111111", expiry = "12/30", cardholderName = "JOHN DOE")

        val vm = PaymentViewModel(
            savedStateHandle = savedState,
            repository = repository,
            dispatcher = dispatcher,
            browserInfoProvider = { browserInfo() },
            clock = virtualClock()
        )
        vm.initialize(token)
        vm.onCardEntryChange(entry)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
        assertEquals(entry, vm.uiState.value.cardEntry)
        assertEquals(
            mapOf("last_transaction_id" to "tx-42", "transaction_id" to "tx-42"),
            savedState.keys().associateWith { savedState.get<Any?>(it) }
        )

        val restored = PaymentViewModel(
            savedStateHandle = savedState,
            repository = repository,
            dispatcher = dispatcher,
            browserInfoProvider = { browserInfo() },
            clock = virtualClock()
        )
        assertNull(restored.uiState.value.cardEntry)
    }

    @Test
    fun `a failed session load shows the error and retry loads the session again`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } throws IOException("offline")

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.sessionLoadFailed)
        assertFalse(vm.uiState.value.isLoading)

        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(sessionData(googlePay = true))
        vm.retrySessionLoad()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.sessionLoadFailed)
        assertNotNull(vm.uiState.value.claims)
        coVerify(exactly = 2) { repository.getSession("session-123", token) }
    }

    @Test
    fun `a second google pay tap is ignored until the sheet closes`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(sessionData(googlePay = true))

        val vm = viewModel()
        vm.initialize(token)
        advanceUntilIdle()

        assertTrue(vm.onGooglePaySheetOpened(mapOf("billing_address" to mapOf("country" to "US"))))
        assertFalse(vm.onGooglePaySheetOpened(mapOf("billing_address" to mapOf("country" to "US"))))

        vm.onGooglePaySheetClosed()
        assertTrue(vm.onGooglePaySheetOpened(mapOf("billing_address" to mapOf("country" to "US"))))
    }

    @Test
    fun `a gateway timeout keeps the key and any other server error drops it`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-70") } returns
            StatusResponse("tx-70", "success", 9999, "EUR", null, null)

        listOf(502 to true, 504 to true, 500 to false).forEach { (code, keepsKey) ->
            val keys = mutableListOf<String>()
            coEvery { repository.submitCard(capture(keys), any()) } throws httpException(code) andThen
                SubmitCardResponse(true, "tx-70", null, null, null)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)
            if (keepsKey) assertEquals(resource(R.string.paycross_error_network), vm.uiState.value.error)

            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(2, keys.size)
            if (keepsKey) assertEquals(keys[0], keys[1]) else assertNotEquals(keys[0], keys[1])
        }
    }

    @Test
    fun `the unanswered key survives process death until the server answers`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-70") } returns
            StatusResponse("tx-70", "success", 9999, "EUR", null, null)
        val afterRestart = SubmitCardResponse(true, "tx-70", null, null, null)

        listOf(true, false).forEach { noAnswer ->
            val keys = mutableListOf<String>()
            if (noAnswer) {
                coEvery { repository.submitCard(capture(keys), any()) } throws IOException("down") andThen afterRestart
            } else {
                coEvery { repository.submitCard(capture(keys), any()) } returns
                    SubmitCardResponse(false, null, null, "Declined", null) andThen afterRestart
            }
            val savedState = SavedStateHandle()

            val vm1 = PaymentViewModel(
                savedStateHandle = savedState,
                repository = repository,
                dispatcher = dispatcher,
                browserInfoProvider = { browserInfo() },
                clock = virtualClock()
            )
            vm1.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm1.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            val vm2 = PaymentViewModel(
                savedStateHandle = savedState,
                repository = repository,
                dispatcher = dispatcher,
                browserInfoProvider = { browserInfo() },
                clock = virtualClock()
            )
            vm2.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm2.submitCard(context, newCard().copy(cvv = "456"), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(2, keys.size)
            if (noAnswer) assertEquals(keys[0], keys[1]) else assertNotEquals(keys[0], keys[1])
        }
    }

    @Test
    fun `success with no transaction id reads the session instead of failing`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getStatus("tx-71") } returns
            StatusResponse("tx-71", "success", 9999, "EUR", null, null)

        listOf<SessionResponse?>(
            sessionResponse(status = "open", latestTransactionId = "tx-71"),
            sessionResponse(status = "open", latestTransactionId = null),
            null
        ).forEachIndexed { index, reread ->
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            coEvery { repository.submitCard(any(), any()) } returns
                SubmitCardResponse(true, null, null, null, null)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            if (reread == null) {
                coEvery { repository.getSession("session-123", token) } throws IOException("offline")
            } else {
                coEvery { repository.getSession("session-123", token) } returns reread
            }
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertNull(vm.uiState.value.error)
            if (index == 0) {
                assertEquals("tx-71", (vm.uiState.value.result as PayCrossResult.Success).transactionId)
            } else {
                assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
            }
        }
    }

    @Test
    fun `a cancel during the challenge reports the status the server holds`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        val challenge = StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null)

        listOf<Pair<StatusResponse?, PayCrossResult>>(
            StatusResponse("tx-42", "success", 9999, "EUR", null, null) to
                PayCrossResult.Success("tx-42", "success", 9999, "EUR"),
            StatusResponse("tx-42", "failed", null, null, null, "retry") to
                PayCrossResult.Failure("tx-42", Recovery.RETRY, "retry"),
            StatusResponse("tx-42", "failed", null, null, null, "verify_before_retry") to
                PayCrossResult.Pending("tx-42", PendingReason.SERVER_VERIFY),
            challenge to PayCrossResult.Cancelled("tx-42"),
            null to PayCrossResult.Pending("tx-42", PendingReason.SERVER_VERIFY),
            StatusResponse("tx-42", "processing", null, null, null, null) to
                PayCrossResult.Pending("tx-42", PendingReason.SERVER_VERIFY)
        ).forEach { (answer, expected) ->
            var cancelled = false
            var reads = 0
            coEvery { repository.getStatus("tx-42") } answers {
                reads++
                if (!cancelled) challenge else answer ?: throw IOException("offline")
            }

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FIRST_POLL_MS)
            dispatcher.scheduler.runCurrent()
            assertTrue(vm.uiState.value.threeDs?.isChallenge == true)

            cancelled = true
            val readsBeforeCancel = reads
            vm.cancelPayment()
            // WHY: advanceUntilIdle jumps the shared clock to the token's exp, so the next pass sees the token as expired
            dispatcher.scheduler.runCurrent()
            assertEquals(expected, vm.uiState.value.result)
            advanceTimeBy(FIRST_POLL_MS)
            assertEquals(readsBeforeCancel + 1, reads)
        }
    }

    @Test
    fun `a second cancel while the cancel read is in flight keeps the first read's result`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        val challenge = StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null)
        val gate = CompletableDeferred<StatusResponse>()
        var cancelled = false
        var cancelReads = 0
        coEvery { repository.getStatus("tx-42") } coAnswers {
            if (!cancelled) challenge
            else if (++cancelReads == 1) gate.await()
            else StatusResponse("tx-42", "failed", null, null, null, "retry")
        }

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)

        cancelled = true
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()
        gate.complete(StatusResponse("tx-42", "success", 9999, "EUR", null, null))
        dispatcher.scheduler.runCurrent()
        assertEquals(PayCrossResult.Success("tx-42", "success", 9999, "EUR"), vm.uiState.value.result)
    }

    @Test
    fun `a result set while the cancel read is in flight is not overwritten`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        val challenge = StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null)
        val gate = CompletableDeferred<StatusResponse>()
        var cancelled = false
        var cancelReads = 0
        coEvery { repository.getStatus("tx-42") } coAnswers {
            if (!cancelled) challenge
            else if (++cancelReads == 1) gate.await()
            else throw IOException("offline")
        }

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)

        cancelled = true
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()
        vm.onThreeDsLoadFailed()
        dispatcher.scheduler.runCurrent()
        gate.complete(StatusResponse("tx-42", "success", 9999, "EUR", null, null))
        dispatcher.scheduler.runCurrent()
        assertEquals(PayCrossResult.Pending("tx-42", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
    }

    @Test
    fun `a cancel with no challenge open reports the transaction without reading its status`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-43", null, null, null)
        var reads = 0
        coEvery { repository.getStatus("tx-43") } answers {
            reads++
            StatusResponse("tx-43", "failed", null, null, null, "change_method")
        }

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        assertEquals("tx-43", vm.lastTransactionId)

        val readsBeforeCancel = reads
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()
        assertEquals(PayCrossResult.Cancelled("tx-43"), vm.uiState.value.result)
        assertEquals(readsBeforeCancel, reads)
    }

    @Test
    fun `a Pay with no answer makes Cancel report pending`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        val pending = PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY)
        val cancelled = PayCrossResult.Cancelled(null)

        listOf<Pair<() -> SubmitCardResponse, PayCrossResult>>(
            { throw IOException("down") } to pending,
            { throw httpException(500) } to pending,
            { throw httpException(502) } to pending,
            { throw RuntimeException("unreadable") } to pending,
            { SubmitCardResponse(null, null, null, "processing", 1) } to pending,
            { throw httpException(409) } to pending,
            { throw SocketTimeoutException("slow") } to pending,
            { throw ConnectException("retry refused").apply { addSuppressed(IOException("reset")) } } to pending,
            { throw httpException(404) } to cancelled,
            { throw httpException(422) } to cancelled,
            { SubmitCardResponse(false, null, null, "refused", null) } to cancelled,
            { throw UnknownHostException("offline") } to cancelled,
            { throw ConnectException("refused") } to cancelled,
            { throw NoRouteToHostException("no route") } to cancelled
        ).forEach { (answer, expected) ->
            coEvery { repository.submitCard(any(), any()) } answers { answer() }

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)
            vm.cancelPayment()

            assertEquals(expected, vm.uiState.value.result)
        }
    }

    @Test
    fun `a later refusal does not clear an unanswered Pay`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(false, null, null, "refused", null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard().copy(pan = "5555555555554444"), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.cancelPayment()

        assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
    }

    @Test
    fun `the same request resent and declined clears the unanswered Pay`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-5", null, null, null)
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "failed", null, null, null, "change_method")

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.cancelPayment()

        assertEquals(PayCrossResult.Cancelled("tx-5"), vm.uiState.value.result)
    }

    @Test
    fun `an accepted Pay under another key leaves the unanswered one in doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        val pending = PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY)

        listOf("retry", "do_not_retry").forEach { recovery ->
            listOf(false, true).forEach { reopened ->
                coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
                    SubmitCardResponse(true, "tx-5", null, null, null)
                coEvery { repository.getStatus("tx-5") } returns
                    StatusResponse("tx-5", "failed", null, null, null, recovery)
                val shared = PaymentLedger()
                var vm = viewModelWith(SavedStateHandle(), shared)
                vm.initialize(token)
                advanceTimeBy(FORM_SETTLE_MS)
                vm.submitCard(context, newCard(), emptyMap())
                advanceTimeBy(FORM_SETTLE_MS)
                if (reopened) {
                    vm = viewModelWith(SavedStateHandle(), shared)
                    vm.initialize(token)
                    advanceTimeBy(FORM_SETTLE_MS)
                }
                val second = if (reopened) newCard() else newCard().copy(pan = "5555555555554444")
                vm.submitCard(context, second, emptyMap())
                advanceTimeBy(FORM_SETTLE_MS)
                if (recovery == "retry") {
                    assertNull(vm.uiState.value.result)
                    vm.cancelPayment()
                }

                assertEquals(pending, vm.uiState.value.result)
            }
        }
    }

    @Test
    fun `a decline read by a 3DS cancel is pending while another Pay is unanswered`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-5", null, null, null)
        var cancelled = false
        coEvery { repository.getStatus("tx-5") } answers {
            if (cancelled) StatusResponse("tx-5", "failed", null, null, null, "retry")
            else StatusResponse("tx-5", "threeds_challenge", null, null, challengeAction(), null)
        }

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard().copy(pan = "5555555555554444"), emptyMap())
        advanceTimeBy(FIRST_POLL_MS)
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
        cancelled = true
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()

        assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
    }

    @Test
    fun `a 3DS cancel while the bank waits is pending while another Pay is unanswered`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-5", null, null, null)
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "threeds_challenge", null, null, challengeAction(), null)

        val vm = viewModel()
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard().copy(pan = "5555555555554444"), emptyMap())
        advanceTimeBy(FIRST_POLL_MS)
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()

        assertEquals(PayCrossResult.Pending("tx-5", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
    }

    @Test
    fun `a challenge left by an earlier sheet gives way to the form and stays in doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        val ledger = PaymentLedger()
        ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))
        val savedState = SavedStateHandle()

        val first = viewModelWith(savedState, ledger)
        first.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        val copy = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        val recreated = viewModelWith(copy, PaymentLedger())
        recreated.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        listOf(first, recreated).forEach { vm ->
            assertNull(vm.uiState.value.threeDs)
            assertFalse(vm.uiState.value.isLoading)
            assertNull(vm.uiState.value.result)
            vm.cancelPayment()
            assertEquals(PayCrossResult.Pending("tx-1", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
        }
    }

    @Test
    fun `a processing payment left by an earlier sheet is resumed up to its challenge`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "processing", null, null, null, null) andThen
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        val ledger = PaymentLedger()
        ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))

        val vm = viewModelWith(SavedStateHandle(), ledger)
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
    }

    @Test
    fun `a sheet recreated during its own challenge keeps showing it`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        val ledger = PaymentLedger()
        ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))

        val vm = viewModelWith(SavedStateHandle(mapOf("transaction_id" to "tx-1")), ledger)
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
    }

    @Test
    fun `a 409 keeps the idempotency key only when it asks for a retry`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "failed", null, null, null, "retry")

        listOf(
            """{"error":"already processing","retry_after":2}""" to true,
            """{"error":"already used"}""" to false
        ).forEach { (body, sameKey) ->
            val keys = mutableListOf<String>()
            coEvery { repository.submitCard(capture(keys), any()) } throws
                HttpException(Response.error<Any>(409, body.toResponseBody())) andThen
                SubmitCardResponse(true, "tx-5", null, null, null)

            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            repeat(2) {
                vm.submitCard(context, newCard(), emptyMap())
                advanceTimeBy(FORM_SETTLE_MS)
            }
            vm.cancelPayment()

            assertEquals(sameKey, keys[0] == keys[1])
            assertEquals(
                if (sameKey) PayCrossResult.Cancelled("tx-5")
                else PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY),
                vm.uiState.value.result
            )
        }
    }

    @Test
    fun `a request that never left does not clear what an earlier send left unanswered`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        val processing = SubmitCardResponse(null, null, null, "processing", 1)

        listOf(true, false).forEach { sameCall ->
            var sends = 0
            coEvery { repository.submitCard(any(), any()) } answers {
                when {
                    ++sends > 1 -> throw ConnectException("refused")
                    sameCall -> processing
                    else -> throw IOException("reset")
                }
            }
            val vm = viewModel()
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            repeat(if (sameCall) 1 else 2) {
                vm.submitCard(context, newCard(), emptyMap())
                advanceTimeBy(FORM_SETTLE_MS)
            }
            vm.cancelPayment()

            assertEquals(2, sends)
            assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
        }
    }

    @Test
    fun `a payment that succeeds or a completed session clears the doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-5", null, null, null)
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "success", 9999, "EUR", null, null)
        val paid = PaymentLedger()
        val vm = viewModelWith(SavedStateHandle(), paid)
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard().copy(pan = "5555555555554444"), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(emptySet<String>(), paid["session-123"]?.unansweredKeys)

        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "completed", latestTransactionId = null)
        val completed = PaymentLedger()
        completed.record("session-123", PaymentDoubt(setOf("key"), null))
        viewModelWith(SavedStateHandle(), completed).initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(completed["session-123"])
    }

    @Test
    fun `a finished session names its transaction over a remembered one`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "failed", null, null, null, "retry")
        coEvery { repository.getStatus("tx-2") } returns
            StatusResponse("tx-2", "success", 9999, "EUR", null, null)

        listOf(
            "completed" to PayCrossResult.Success("tx-2", "success", 9999, "EUR"),
            "expired" to PayCrossResult.Failure("tx-2", Recovery.RESTART)
        ).forEach { (status, expected) ->
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = status, latestTransactionId = "tx-2")
            val ledger = PaymentLedger()
            ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))
            val vm = viewModelWith(SavedStateHandle(), ledger)
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(expected, vm.uiState.value.result)
        }
    }

    @Test
    fun `expiry after an unanswered Pay reports pending`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down")

        val vm = viewModel()
        vm.initialize(shortLivedToken)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceUntilIdle()

        assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
    }

    @Test
    fun `an expired token with a restored payment reports pending`() = runTest(dispatcher.scheduler) {
        listOf(mapOf("transaction_id" to "tx-9"), emptyMap()).forEach { saved ->
            val vm = viewModelWith(SavedStateHandle(saved), PaymentLedger(), clock = { 4_000_000L })
            vm.initialize(shortLivedToken)
            advanceUntilIdle()

            assertEquals(
                PayCrossResult.Pending(saved["transaction_id"], PendingReason.SERVER_VERIFY),
                vm.uiState.value.result
            )
        }
    }

    @Test
    fun `a second sheet in the same process knows of the unanswered Pay`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down")
        val shared = PaymentLedger()
        val first = viewModelWith(SavedStateHandle(), shared)
        first.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        first.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        listOf(
            shared to PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY),
            PaymentLedger() to PayCrossResult.Cancelled(null)
        ).forEach { (ledger, expected) ->
            val second = viewModelWith(SavedStateHandle(), ledger)
            second.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            second.cancelPayment()

            assertEquals(expected, second.uiState.value.result)
        }
    }

    @Test
    fun `a final decline leaves nothing in doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-8", null, null, null)
        coEvery { repository.getStatus("tx-8") } returns
            StatusResponse("tx-8", "failed", null, null, null, "do_not_retry")
        val shared = PaymentLedger()
        val first = viewModelWith(SavedStateHandle(), shared)
        first.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        first.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        val second = viewModelWith(SavedStateHandle(), shared)
        second.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        second.cancelPayment()

        assertEquals(PayCrossResult.Cancelled(null), second.uiState.value.result)
    }

    @Test
    fun `a process death during Pay keeps the doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } coAnswers { awaitCancellation() }
        val savedState = SavedStateHandle()
        val first = viewModelWith(savedState, PaymentLedger())
        first.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        first.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        val copy = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        val restored = viewModelWith(copy, PaymentLedger())
        restored.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        restored.cancelPayment()

        assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), restored.uiState.value.result)
        // WHY: the unanswered Pay keeps the first sheet loading, so its expiry timer would poll virtual time for ever.
        first.viewModelScope.cancel()
    }

    @Test
    fun `a retryable decline is reported while the sheet stays open`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-6", null, null, null)
        coEvery { repository.getStatus("tx-6") } returns
            StatusResponse("tx-6", "failed", null, null, null, "change_method")
        val reports = mutableListOf<PayCrossFailedAttempt>()

        val vm = viewModel(onFailedAttempt = { reports += it })
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(listOf(PayCrossFailedAttempt("tx-6", Recovery.CHANGE_METHOD, "change_method")), reports)
        assertNull(vm.uiState.value.result)
    }

    @Test
    fun `a final decline is reported and the result follows`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-6", null, null, null)
        coEvery { repository.getStatus("tx-6") } returns
            StatusResponse("tx-6", "failed", null, null, null, "do_not_retry")
        val reports = mutableListOf<PayCrossFailedAttempt>()
        val resultsAtReport = mutableListOf<PayCrossResult?>()
        lateinit var vm: PaymentViewModel

        vm = viewModel(onFailedAttempt = {
            reports += it
            resultsAtReport += vm.uiState.value.result
        })
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(listOf(PayCrossFailedAttempt("tx-6", Recovery.DO_NOT_RETRY, "do_not_retry")), reports)
        assertEquals(listOf<PayCrossResult?>(null), resultsAtReport)
        assertTrue(vm.uiState.value.result is PayCrossResult.Failure)
    }

    @Test
    fun `a decline behind an unanswered Pay is reported though the result is pending`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThen
            SubmitCardResponse(true, "tx-5", null, null, null)
        coEvery { repository.getStatus("tx-5") } returns
            StatusResponse("tx-5", "failed", null, null, null, "do_not_retry")
        val reports = mutableListOf<PayCrossFailedAttempt>()

        val vm = viewModel(onFailedAttempt = { reports += it })
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        vm.submitCard(context, newCard().copy(pan = "5555555555554444"), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY), vm.uiState.value.result)
        assertEquals(listOf(PayCrossFailedAttempt("tx-5", Recovery.DO_NOT_RETRY, "do_not_retry")), reports)
    }

    @Test
    fun `a refused Pay is reported without a transaction id`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        val refusals: List<Pair<String, () -> SubmitCardResponse>> = listOf(
            "HTTP 422" to { throw httpException(422) },
            "success false" to { SubmitCardResponse(false, null, null, "Declined", null) }
        )
        for ((name, answer) in refusals) {
            coEvery { repository.submitCard(any(), any()) } answers { answer() }
            val reports = mutableListOf<PayCrossFailedAttempt>()

            val vm = viewModel(onFailedAttempt = { reports += it })
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(name, listOf(PayCrossFailedAttempt(null, Recovery.RETRY, null)), reports)
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `a Pay that could not leave is reported, a resend of an unanswered one is not`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.submitCard(any(), any()) } throws UnknownHostException()
        val notSent = mutableListOf<PayCrossFailedAttempt>()

        val first = viewModel(onFailedAttempt = { notSent += it })
        first.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        first.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(listOf(PayCrossFailedAttempt(null, Recovery.RETRY, null)), notSent)
        first.viewModelScope.cancel()

        coEvery { repository.submitCard(any(), any()) } throws IOException("down") andThenThrows UnknownHostException()
        val resent = mutableListOf<PayCrossFailedAttempt>()

        val second = viewModel(onFailedAttempt = { resent += it })
        second.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        second.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)
        second.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FORM_SETTLE_MS)

        coVerify(exactly = 3) { repository.submitCard(any(), any()) }
        assertEquals(emptyList<PayCrossFailedAttempt>(), resent)
        second.viewModelScope.cancel()
    }

    @Test
    fun `an unclear outcome reports nothing`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-6") } returns
            StatusResponse("tx-6", "failed", null, null, null, "verify_before_retry")
        val outcomes: List<Pair<String, () -> SubmitCardResponse>> = listOf(
            "IOException" to { throw IOException("down") },
            "HTTP 500" to { throw httpException(500) },
            "HTTP 409" to { throw httpException(409) },
            "verify_before_retry" to { SubmitCardResponse(true, "tx-6", null, null, null) }
        )
        for ((name, answer) in outcomes) {
            coEvery { repository.submitCard(any(), any()) } answers { answer() }
            val reports = mutableListOf<PayCrossFailedAttempt>()

            val vm = viewModel(onFailedAttempt = { reports += it })
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)

            assertEquals(name, emptyList<PayCrossFailedAttempt>(), reports)
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun `a 3-D Secure cancel that reads a decline reports it`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession("session-123", token) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        var cancelled = false
        coEvery { repository.getStatus("tx-42") } answers {
            if (cancelled) StatusResponse("tx-42", "failed", null, null, null, "do_not_retry")
            else StatusResponse("tx-42", "threeds_challenge", null, null, challengeAction(), null)
        }
        val reports = mutableListOf<PayCrossFailedAttempt>()

        val vm = viewModel(onFailedAttempt = { reports += it })
        vm.initialize(token)
        advanceTimeBy(FIRST_POLL_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.threeDs?.isChallenge == true)
        cancelled = true
        vm.cancelPayment()
        dispatcher.scheduler.runCurrent()

        assertEquals(listOf(PayCrossFailedAttempt("tx-42", Recovery.DO_NOT_RETRY, "do_not_retry")), reports)
        assertTrue(vm.uiState.value.result is PayCrossResult.Failure)
    }

    @Test
    fun `cancel on the form and session expiry report nothing`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        val reports = mutableListOf<PayCrossFailedAttempt>()

        val cancelledVm = viewModel(onFailedAttempt = { reports += it })
        cancelledVm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        cancelledVm.cancelPayment()
        assertEquals(PayCrossResult.Cancelled(null), cancelledVm.uiState.value.result)
        cancelledVm.viewModelScope.cancel()

        val expiredVm = viewModel(onFailedAttempt = { reports += it })
        expiredVm.initialize(shortLivedToken)
        advanceUntilIdle()

        assertEquals(PayCrossResult.Failure(null, Recovery.RESTART), expiredVm.uiState.value.result)
        assertEquals(emptyList<PayCrossFailedAttempt>(), reports)
    }

    @Test
    fun `a refusal before the key lookup keeps an unanswered Pay in doubt and reports nothing`() =
        runTest(dispatcher.scheduler) {
            coEvery { repository.getSession(any(), any()) } returns
                sessionResponse(status = "open", latestTransactionId = null)
            for (code in listOf(401, 403, 429)) {
                val keys = mutableListOf<String>()
                coEvery { repository.submitCard(capture(keys), any()) } throws
                    IOException("timeout") andThenThrows httpException(code)
                val reports = mutableListOf<PayCrossFailedAttempt>()

                val vm = viewModel(onFailedAttempt = { reports += it })
                vm.initialize(token)
                advanceTimeBy(FORM_SETTLE_MS)
                repeat(3) {
                    vm.submitCard(context, newCard(), emptyMap())
                    advanceTimeBy(FORM_SETTLE_MS)
                }
                vm.cancelPayment()

                assertEquals("HTTP $code", 1, keys.toSet().size)
                assertEquals("HTTP $code", emptyList<PayCrossFailedAttempt>(), reports)
                assertEquals(
                    "HTTP $code",
                    PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY),
                    vm.uiState.value.result
                )
                vm.viewModelScope.cancel()
            }
        }

    @Test
    fun `a failed first read of an earlier sheet's payment finishes pending`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-1") } throws httpException(404) andThen
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        val ledger = PaymentLedger()
        ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))

        val vm = viewModelWith(SavedStateHandle(), ledger)
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertEquals(PayCrossResult.Pending("tx-1", PendingReason.SERVER_VERIFY), vm.uiState.value.result)
        coVerify(exactly = 1) { repository.getStatus("tx-1") }
        vm.viewModelScope.cancel()

        coEvery { repository.getStatus("tx-1") } throws httpException(404) andThen
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        val recreated = viewModelWith(SavedStateHandle(mapOf("transaction_id" to "tx-1")), ledger)
        recreated.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)

        assertNull(recreated.uiState.value.result)
        assertTrue(recreated.uiState.value.threeDs?.isChallenge == true)
        recreated.viewModelScope.cancel()
    }

    @Test
    fun `an accepted Pay that replaces a waiting transaction keeps it in doubt`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = null)
        coEvery { repository.getStatus("tx-1") } returns
            StatusResponse("tx-1", "threeds_challenge", null, null, challengeAction(), null)
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(true, "tx-2", null, null, null)
        val unnamed = PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY)
        val cases = listOf(
            Triple(StatusResponse("tx-2", "failed", null, null, null, "do_not_retry"), false, unnamed),
            Triple(StatusResponse("tx-2", "failed", null, null, null, "retry"), true, unnamed),
            Triple(
                StatusResponse("tx-2", "threeds_challenge", null, null, challengeAction(), null),
                true,
                PayCrossResult.Pending("tx-2", PendingReason.SERVER_VERIFY)
            )
        )

        for ((status, cancels, expected) in cases) {
            coEvery { repository.getStatus("tx-2") } returns status
            val ledger = PaymentLedger()
            ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))

            val vm = viewModelWith(SavedStateHandle(), ledger)
            vm.initialize(token)
            advanceTimeBy(FORM_SETTLE_MS)
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FIRST_POLL_MS)
            if (cancels) {
                vm.cancelPayment()
                dispatcher.scheduler.runCurrent()
            }

            assertEquals("${status.status} ${status.recovery}", expected, vm.uiState.value.result)
            vm.viewModelScope.cancel()
        }

        coEvery { repository.getStatus("tx-2") } returns StatusResponse("tx-2", "success", null, null, null, null)
        val ledger = PaymentLedger()
        ledger.record("session-123", PaymentDoubt(emptySet(), "tx-1"))
        val paid = viewModelWith(SavedStateHandle(), ledger)
        paid.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        paid.submitCard(context, newCard(), emptyMap())
        advanceTimeBy(FIRST_POLL_MS)

        assertTrue(paid.uiState.value.result is PayCrossResult.Success)
        assertEquals(emptySet<String>(), ledger["session-123"]?.unansweredKeys)
        paid.viewModelScope.cancel()
    }

    @Test
    fun `a decline read twice is reported once, a refusal every time`() = runTest(dispatcher.scheduler) {
        coEvery { repository.getSession(any(), any()) } returns
            sessionResponse(status = "open", latestTransactionId = "tx-42")
        coEvery { repository.getStatus("tx-42") } returns
            StatusResponse("tx-42", "failed", null, null, null, "retry")
        coEvery { repository.submitCard(any(), any()) } returns
            SubmitCardResponse(false, null, null, "Declined", null)
        val reports = mutableListOf<PayCrossFailedAttempt>()

        val vm = viewModel(onFailedAttempt = { reports += it })
        vm.initialize(token)
        advanceTimeBy(FORM_SETTLE_MS)
        vm.onThreeDsLoadFailed()
        dispatcher.scheduler.runCurrent()
        repeat(2) {
            vm.submitCard(context, newCard(), emptyMap())
            advanceTimeBy(FORM_SETTLE_MS)
        }

        assertEquals(listOf("tx-42", null, null), reports.map { it.transactionId })
        vm.viewModelScope.cancel()
    }

    private fun TestScope.viewModelWith(
        savedState: SavedStateHandle,
        ledger: PaymentLedger,
        clock: () -> Long = virtualClock()
    ) = PaymentViewModel(
        savedStateHandle = savedState,
        repository = repository,
        dispatcher = dispatcher,
        browserInfoProvider = { browserInfo() },
        clock = clock,
        ledger = ledger
    )

    private fun sessionResponse(status: String, latestTransactionId: String?) =
        SessionResponse("session-123", status, latestTransactionId, null)

    private fun sessionResponse(data: SessionData) =
        SessionResponse("session-123", "open", null, data)

    private fun sessionData(
        googlePay: Boolean? = null,
        accountFunding: Boolean? = null,
        savedCards: List<SavedCard>? = null,
        savedCardsConfig: SavedCardsConfig? = null
    ) = SessionData(
        locale = null,
        returnUrl = null,
        successUrl = null,
        fieldGroups = null,
        merchantCountry = null,
        saveCardConfig = null,
        savedCards = savedCards,
        savedCardsConfig = savedCardsConfig,
        wallets = googlePay?.let { WalletsAvailability(applePay = null, googlePay = it) },
        accountFunding = accountFunding,
        googlePay = null
    )

    private fun savedCard(uuid: String, maskedPan: String = "411111******1111") = SavedCard(
        uuid = uuid,
        maskedPan = maskedPan,
        cardBrand = "visa",
        expireMonth = "12",
        expireYear = "2030",
        cardholderName = "JOHN DOE"
    )

    private fun challengeAction() =
        ThreeDsAction("https://acs.bank.com/3ds/challenge", "POST", mapOf("creq" to "abc"))

    private fun newCard() = CardFormData(
        cardholderName = "JOHN DOE",
        pan = "4111111111111111",
        expireMonth = "12",
        expireYear = "2030",
        cvv = "123",
        savedUuid = null,
        saveCard = false
    )

    private fun browserInfo() = BrowserInfo(
        userAgent = "ua",
        screenWidth = 1,
        screenHeight = 1,
        colorDepth = 24,
        timezoneOffset = 0,
        language = "en",
        acceptHeader = "*/*",
        javaEnabled = false,
        javascriptEnabled = true
    )

    private val paymentDataJson = """
        {
          "apiVersionMinor": 0,
          "apiVersion": 2,
          "paymentMethodData": {
            "description": "Visa 1234",
            "tokenizationData": {
              "type": "PAYMENT_GATEWAY",
              "token": "{\"signature\":\"MEQ==\",\"protocolVersion\":\"ECv2\",\"signedMessage\":\"{}\"}"
            },
            "type": "CARD",
            "info": {"cardNetwork": "VISA", "cardDetails": "1234"}
          }
        }
    """.trimIndent()

    private companion object {
        const val FORM_SETTLE_MS = 60_000L
        const val FIRST_POLL_MS = 1_500L
    }

    private fun httpException(code: Int) =
        HttpException(Response.error<Any>(code, "".toResponseBody()))

    private fun resource(id: Int, vararg args: String) = UiText.Resource(id, args.toList())
}
