package com.paycross.sdk.internal.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonParser
import com.paycross.sdk.PayCrossFailedAttempt
import com.paycross.sdk.PayCrossResult
import com.paycross.sdk.PendingReason
import com.paycross.sdk.R
import com.paycross.sdk.Recovery
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.JwtParser
import com.paycross.sdk.internal.api.models.BrowserInfo
import com.paycross.sdk.internal.api.models.CardData
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.api.models.SessionStatus
import com.paycross.sdk.internal.api.models.StatusResponse
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import com.paycross.sdk.internal.api.models.ThreeDsAction
import com.paycross.sdk.internal.api.models.WalletToken
import com.paycross.sdk.internal.repository.PaymentRepository
import com.paycross.sdk.internal.repository.RemoveSavedCardResult
import com.paycross.sdk.internal.util.BrowserInfoProvider
import com.paycross.sdk.internal.util.IdempotencyKey
import com.paycross.sdk.internal.util.UiText
import com.paycross.sdk.internal.wallet.GooglePayRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.Calendar
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal data class CardEntry(
    val number: String,
    val expiry: String,
    val cardholderName: String
)

internal data class PaymentUiState(
    val isLoading: Boolean = true,
    val error: UiText? = null,
    val sessionData: SessionData? = null,
    val claims: JwtClaims? = null,
    val threeDs: ThreeDsUi? = null,
    val result: PayCrossResult? = null,
    val googlePayAvailable: Boolean = false,
    val selectedSavedCardUuid: String? = null,
    val cardEntry: CardEntry? = null,
    val sessionLoadFailed: Boolean = false
)

internal data class ThreeDsUi(
    val action: ThreeDsAction,
    val isChallenge: Boolean
)

internal data class PaymentDoubt(val unansweredKeys: Set<String>, val transactionId: String?)

internal class PaymentLedger {
    private val doubts = ConcurrentHashMap<String, PaymentDoubt>()

    operator fun get(sessionId: String): PaymentDoubt? = doubts[sessionId]

    fun record(sessionId: String, doubt: PaymentDoubt) {
        if (doubt.unansweredKeys.isNotEmpty() || doubt.transactionId != null) doubts[sessionId] = doubt
        else doubts.remove(sessionId)
    }

    companion object {
        val process = PaymentLedger()
    }
}

internal class PaymentViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val repository: PaymentRepository = PaymentRepository(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val browserInfoProvider: (Context) -> BrowserInfo = BrowserInfoProvider::collect,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ledger: PaymentLedger = PaymentLedger(),
    private val onFailedAttempt: (PayCrossFailedAttempt) -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(PaymentUiState())
    val uiState: StateFlow<PaymentUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var sessionExpiryJob: Job? = null
    private var cancelJob: Job? = null
    private val handledThreeDsActions = mutableSetOf<String>()
    private var unansweredSubmit: Pair<String, SubmitCardRequest>? = null
    private var googlePayPending = false

    // Added on the UI thread and removed on a background dispatcher, so the set must be concurrent. add() returning false is the guard against a second confirm.
    private val removalsInFlight: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())

    private val reportedFailures: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())

    private var sessionToken: String = ""

    private var transactionId: String?
        get() = savedStateHandle[KEY_TRANSACTION_ID]
        set(value) {
            savedStateHandle[KEY_TRANSACTION_ID] = value
            recordDoubt()
        }

    private var unansweredPays: Set<String>
        get() = savedStateHandle.get<ArrayList<String>>(KEY_UNANSWERED_PAYS)?.toSet().orEmpty()
        set(value) {
            if (value.isEmpty()) savedStateHandle.remove<ArrayList<String>>(KEY_UNANSWERED_PAYS)
            else savedStateHandle[KEY_UNANSWERED_PAYS] = ArrayList(value)
            recordDoubt()
        }

    private val lostPay: Boolean
        get() = unansweredPays.isNotEmpty()

    private val mayHavePaid: Boolean
        get() = lostPay || transactionId != null

    private var ledgerSessionId: String? = null

    private fun recordDoubt() {
        ledgerSessionId?.let { ledger.record(it, PaymentDoubt(unansweredPays, transactionId)) }
    }

    private fun restoreDoubt(sessionId: String) {
        val known = ledger[sessionId]
        ledgerSessionId = sessionId
        if (known != null) unansweredPays = unansweredPays + known.unansweredKeys
        if (transactionId == null) {
            known?.transactionId?.let {
                savedStateHandle[KEY_EARLIER_SHEET_TRANSACTION_ID] = it
                transactionId = it
            }
        }
        recordDoubt()
    }

    var lastTransactionId: String?
        get() = savedStateHandle[KEY_LAST_TRANSACTION_ID]
        private set(value) { savedStateHandle[KEY_LAST_TRANSACTION_ID] = value }

    fun initialize(token: String) {
        if (_uiState.value.claims != null) return

        sessionToken = token

        viewModelScope.launch(dispatcher) {
            val claims = try {
                JwtParser.parse(token)
            } catch (e: IllegalArgumentException) {
                failInitialization(UiText.Resource(R.string.paycross_error_invalid_token))
                return@launch
            }

            restoreDoubt(claims.sessionId)

            if (claims.isExpired(clock() / 1000)) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        result = PayCrossResult.Pending(transactionId, PendingReason.SERVER_VERIFY)
                    )
                }
                return@launch
            }

            val session = try {
                repository.getSession(claims.sessionId, token)
            } catch (e: IOException) {
                failSessionLoad()
                return@launch
            } catch (e: HttpException) {
                failSessionLoad()
                return@launch
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    sessionData = session.data?.withoutExpiredCards(),
                    claims = claims,
                    selectedSavedCardUuid = preselectedSavedCardUuid(session.data)
                )
            }

            val resumeTransactionId = when (session?.status) {
                // WHY: a finished session names its own transaction; a remembered one may be an older, declined attempt.
                SessionStatus.COMPLETED, SessionStatus.EXPIRED -> session?.latestTransactionId ?: transactionId
                else -> transactionId ?: session?.latestTransactionId
            }
            if (session?.status == SessionStatus.COMPLETED) unansweredPays = emptySet()

            when (session?.status) {
                SessionStatus.EXPIRED -> _uiState.update {
                    it.copy(result = PayCrossResult.Failure(resumeTransactionId, Recovery.RESTART))
                }
                SessionStatus.COMPLETED -> when (resumeTransactionId) {
                    null -> _uiState.update {
                        it.copy(
                            result = PayCrossResult.Success(
                                transactionId = "",
                                status = "success",
                                amount = claims.amount,
                                currency = claims.currency
                            )
                        )
                    }
                    else -> pollStatus(resumeTransactionId)
                }
                else -> {
                    claims.expiresAt?.let { watchSessionExpiry(it) }
                    resumeTransactionId?.let {
                        pollStatus(it, fromEarlierSheet = it == savedStateHandle[KEY_EARLIER_SHEET_TRANSACTION_ID])
                    }
                }
            }
        }
    }

    fun retrySessionLoad() {
        _uiState.update { it.copy(isLoading = true, sessionLoadFailed = false) }
        initialize(sessionToken)
    }

    private fun failSessionLoad() {
        _uiState.update { it.copy(isLoading = false, sessionLoadFailed = true) }
    }

    private fun failInitialization(message: UiText) {
        _uiState.update {
            it.copy(
                isLoading = false,
                error = message,
                result = PayCrossResult.Failure(null, Recovery.RESTART)
            )
        }
    }

    private fun preselectedSavedCardUuid(data: SessionData?): String? =
        if (data?.preselectsSavedCard == true) data.savedCards?.firstOrNull { !it.isExpired() }?.uuid else null

    private fun SessionData.withoutExpiredCards(): SessionData =
        copy(savedCards = savedCards?.filterNot { it.isExpired() })

    private fun SavedCard.isExpired(): Boolean {
        val month = expireMonth.toIntOrNull() ?: return false
        val rawYear = expireYear.toIntOrNull() ?: return false
        val year = if (rawYear < 100) rawYear + 2000 else rawYear
        val now = Calendar.getInstance().apply { timeInMillis = clock() }
        return year < now.get(Calendar.YEAR) ||
            (year == now.get(Calendar.YEAR) && month < now.get(Calendar.MONTH) + 1)
    }

    fun selectSavedCard(uuid: String?) {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(selectedSavedCardUuid = uuid) }
    }

    fun onCardEntryChange(entry: CardEntry) {
        _uiState.update { it.copy(cardEntry = entry) }
    }

    fun removeSavedCard(uuid: String) {
        if (_uiState.value.isLoading) return
        if (!removalsInFlight.add(uuid)) return

        viewModelScope.launch(dispatcher) {
            try {
                when (repository.removeSavedCard(uuid, sessionToken)) {
                    RemoveSavedCardResult.Removed,
                    RemoveSavedCardResult.NotFound -> _uiState.update { state ->
                        state.copy(
                            error = state.error.takeIf { it != REMOVE_CARD_ERROR },
                            sessionData = state.sessionData?.let { data ->
                                data.copy(
                                    savedCards = data.savedCards?.filterNot { it.uuid == uuid }
                                )
                            },
                            selectedSavedCardUuid =
                                state.selectedSavedCardUuid.takeIf { it != uuid }
                        )
                    }
                    else -> _uiState.update { it.copy(error = REMOVE_CARD_ERROR) }
                }
            } finally {
                removalsInFlight.remove(uuid)
            }
        }
    }

    private fun beginSubmit(): Boolean {
        if (pollJob?.isActive == true) return false
        var started = false
        _uiState.update {
            started = !it.isLoading
            if (started) it.copy(isLoading = true, error = null) else it
        }
        return started
    }

    fun submitCard(
        context: Context,
        card: CardFormData,
        fieldValues: Map<String, Map<String, String>>
    ) {
        if (!beginSubmit()) return
        viewModelScope.launch(dispatcher) {
            val cardData = if (card.savedUuid != null) {
                CardData(savedUuid = card.savedUuid, cvv = card.cvv)
            } else {
                CardData(
                    cardholderName = card.cardholderName,
                    pan = card.pan?.replace("\\s".toRegex(), ""),
                    expireMonth = card.expireMonth,
                    expireYear = card.expireYear,
                    cvv = card.cvv,
                    save = if (card.saveCard) true else null
                )
            }

            val request = SubmitCardRequest(
                session = sessionToken,
                paymentMethod = "card",
                card = cardData,
                browserInfo = browserInfoProvider(context),
                fieldGroups = fieldValues.takeIf { it.isNotEmpty() }
            )

            submitWithRetry(request)
        }
    }

    fun onGooglePayReadiness(deviceReady: Boolean) {
        _uiState.update {
            it.copy(
                googlePayAvailable = deviceReady && GooglePayRequests.isSessionEligible(it.sessionData)
            )
        }
    }

    // SavedStateHandle, so a process death while the Google Pay sheet is up (it runs in Google's UI) still submits the entered values.
    fun onGooglePaySheetOpened(fieldValues: Map<String, Map<String, String>>): Boolean {
        if (googlePayPending) return false
        googlePayPending = true
        savedStateHandle[KEY_GOOGLE_PAY_FIELDS] =
            HashMap(fieldValues.mapValues { HashMap(it.value) })
        return true
    }

    fun onGooglePaySheetClosed() {
        googlePayPending = false
    }

    fun onGooglePayFailed() {
        googlePayPending = false
        _uiState.update { it.copy(isLoading = false, error = PAYMENT_FAILED) }
    }

    fun submitGooglePay(context: Context, paymentDataJson: String) {
        if (!beginSubmit()) return
        viewModelScope.launch(dispatcher) {
            // Google's ECv2 signature covers the token string byte for byte, so the payload is embedded as a Gson tree unchanged.
            val paymentMethodData = try {
                JsonParser.parseString(paymentDataJson).asJsonObject
                    .getAsJsonObject("paymentMethodData")
            } catch (e: RuntimeException) {
                null
            }
            if (paymentMethodData == null) {
                _uiState.update {
                    it.copy(isLoading = false, error = PAYMENT_FAILED)
                }
                return@launch
            }

            val fieldValues: Map<String, Map<String, String>>? =
                savedStateHandle.get<HashMap<String, HashMap<String, String>>>(KEY_GOOGLE_PAY_FIELDS)

            val request = SubmitCardRequest(
                session = sessionToken,
                paymentMethod = "google_pay",
                walletToken = WalletToken(type = "google_pay", data = paymentMethodData),
                browserInfo = browserInfoProvider(context),
                fieldGroups = fieldValues?.takeIf { it.isNotEmpty() }
            )

            submitWithRetry(request)
        }
    }

    private suspend fun submitWithRetry(request: SubmitCardRequest) {
        // WHY: retry_after responses reuse the key, and so does a Pay that got no response; after process death the saved key is reused for any request, because the server answers a key it has seen with its first answer.
        val pending = unansweredSubmit
        val idempotencyKey = when {
            pending != null && pending.second == request -> pending.first
            pending == null -> savedStateHandle.get<String>(KEY_UNANSWERED_KEY) ?: IdempotencyKey.generate()
            else -> IdempotencyKey.generate()
        }
        unansweredSubmit = null
        savedStateHandle[KEY_UNANSWERED_KEY] = idempotencyKey
        val wasUnanswered = idempotencyKey in unansweredPays
        unansweredPays = unansweredPays + idempotencyKey

        repeat(MAX_SUBMIT_ATTEMPTS) { attempt ->
            val response = try {
                repository.submitCard(idempotencyKey, request)
            } catch (e: IOException) {
                if (!wasUnanswered && attempt == 0 && e.provesNotSent()) {
                    unansweredPays -= idempotencyKey
                    reportFailedAttempt(null, Recovery.RETRY, null)
                }
                unansweredSubmit = idempotencyKey to request
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = UiText.Resource(R.string.paycross_error_network)
                    )
                }
                return
            } catch (e: HttpException) {
                // WHY: the server answers these before it looks up the key, so they say nothing about an earlier send of it.
                val stillInDoubt = (wasUnanswered || attempt > 0) && e.code() in CODES_BEFORE_KEY_LOOKUP
                // WHY: after a 409 the server may still be processing this key.
                if (!stillInDoubt && e.code() < 500 && e.code() != HTTP_CONFLICT) {
                    unansweredPays -= idempotencyKey
                    reportFailedAttempt(null, Recovery.RETRY, null)
                }
                val gatewayError = e.code() == 502 || e.code() == 504
                if (gatewayError || stillInDoubt || e.isStillProcessing()) {
                    unansweredSubmit = idempotencyKey to request
                } else {
                    forgetUnansweredKey()
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = if (gatewayError) UiText.Resource(R.string.paycross_error_network) else SUBMISSION_FAILED
                    )
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                forgetUnansweredKey()
                _uiState.update {
                    it.copy(isLoading = false, error = SUBMISSION_FAILED)
                }
                return
            }

            when {
                response.success == true -> {
                    forgetUnansweredKey()
                    val id = response.transactionId
                    if (id != null) {
                        acceptTransaction(id)
                        unansweredPays -= idempotencyKey
                        pollStatus(id)
                    } else {
                        resolveSuccessWithoutId(idempotencyKey)
                    }
                    return
                }
                response.retryAfter != null -> delay(response.retryAfter * 1000L)
                else -> {
                    unansweredPays -= idempotencyKey
                    forgetUnansweredKey()
                    reportFailedAttempt(null, Recovery.RETRY, null)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = response.error?.let(UiText::Raw) ?: SUBMISSION_FAILED
                        )
                    }
                    return
                }
            }
        }

        forgetUnansweredKey()
        _uiState.update {
            it.copy(isLoading = false, error = SUBMISSION_FAILED)
        }
    }

    // WHY: of the 409 answers only "still processing" carries retry_after; the others reject the key for good.
    private fun HttpException.isStillProcessing(): Boolean = code() == HTTP_CONFLICT &&
        runCatching {
            JsonParser.parseString(response()?.errorBody()?.string()).asJsonObject.get("retry_after")?.isJsonNull == false
        }.getOrDefault(false)

    // WHY: OkHttp resends on its own; an earlier try that may have left the phone rides along as suppressed.
    private fun Throwable.provesNotSent(): Boolean =
        (this is UnknownHostException || this is ConnectException || this is NoRouteToHostException) &&
            suppressedExceptions.all { it.provesNotSent() }

    private suspend fun resolveSuccessWithoutId(idempotencyKey: String) {
        val latest = try {
            _uiState.value.claims?.let { repository.getSession(it.sessionId, sessionToken).latestTransactionId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

        if (latest != null) {
            acceptTransaction(latest)
            unansweredPays -= idempotencyKey
            pollStatus(latest)
        } else {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    result = PayCrossResult.Pending(transactionId = null, reason = PendingReason.SERVER_VERIFY)
                )
            }
        }
    }

    private fun acceptTransaction(id: String) {
        val replaced = transactionId
        if (replaced != null && replaced != id) unansweredPays += REPLACED_PAY
        transactionId = id
    }

    private fun forgetUnansweredKey() {
        savedStateHandle.remove<String>(KEY_UNANSWERED_KEY)
    }

    private fun pollStatus(transactionId: String, fromEarlierSheet: Boolean = false) {
        if (pollJob?.isActive == true) return
        if (!fromEarlierSheet) savedStateHandle.remove<String>(KEY_EARLIER_SHEET_TRANSACTION_ID)
        lastTransactionId = transactionId
        this.transactionId = transactionId

        _uiState.update { it.copy(isLoading = true) }
        pollJob = viewModelScope.launch(dispatcher) {
            val started = clock()
            val deadline = started + POLL_DEADLINE_MS
            var earlierSheet = fromEarlierSheet

            while (clock() < deadline) {
                try {
                    val status = repository.getStatus(transactionId)
                    // WHY: a challenge an earlier sheet left may be spent, and showing it again would block paying another way.
                    if (earlierSheet && status.status.startsWith(STATUS_THREEDS_PREFIX)) {
                        _uiState.update { it.copy(isLoading = false) }
                        return@launch
                    }
                    if (earlierSheet) {
                        earlierSheet = false
                        savedStateHandle.remove<String>(KEY_EARLIER_SHEET_TRANSACTION_ID)
                    }
                    if (handleStatus(status)) return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (earlierSheet) {
                        _uiState.update {
                            if (it.result != null) it
                            else it.copy(
                                isLoading = false,
                                result = PayCrossResult.Pending(transactionId, PendingReason.SERVER_VERIFY)
                            )
                        }
                        return@launch
                    }
                }

                delay(pollIntervalMs(clock() - started))
            }

            // A deadline is not a failed payment: the authorization may still complete, so no failure is reported.
            _uiState.update {
                it.copy(
                    isLoading = false,
                    threeDs = null,
                    result = PayCrossResult.Pending(transactionId, PendingReason.POLL_TIMEOUT)
                )
            }
        }
    }

    private fun successFrom(status: StatusResponse): PayCrossResult.Success {
        val claims = _uiState.value.claims
        return PayCrossResult.Success(
            transactionId = status.transactionId,
            status = status.status,
            amount = status.amount ?: claims?.amount ?: 0L,
            currency = status.currency ?: claims?.currency ?: "",
            savedCardToken = status.savedToken
        )
    }

    private fun handleStatus(status: StatusResponse): Boolean {
        when (status.status) {
            STATUS_SUCCESS, STATUS_AUTHORIZED -> {
                unansweredPays = emptySet()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        threeDs = null,
                        result = successFrom(status)
                    )
                }
            }
            STATUS_FAILED -> {
                val recovery = Recovery.fromString(status.recovery)
                if (recovery == Recovery.VERIFY_BEFORE_RETRY) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            threeDs = null,
                            result = PayCrossResult.Pending(
                                transactionId = status.transactionId,
                                reason = PendingReason.SERVER_VERIFY
                            )
                        )
                    }
                } else if (recovery.isRetryable) {
                    reportFailedAttempt(status.transactionId, recovery, status.recovery)
                    transactionId = null
                    handledThreeDsActions.clear()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            threeDs = null,
                            error = PAYMENT_FAILED
                        )
                    }
                } else {
                    reportFailedAttempt(status.transactionId, recovery, status.recovery)
                    transactionId = null
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            threeDs = null,
                            result = declineResult(status.transactionId, recovery, status.recovery)
                        )
                    }
                }
            }
            STATUS_THREEDS_FINGERPRINT, STATUS_THREEDS_CHALLENGE -> {
                val action = status.action ?: return false
                val key = "${status.status}|${action.url}|${action.data}"
                if (handledThreeDsActions.add(key)) {
                    _uiState.update {
                        it.copy(
                            threeDs = ThreeDsUi(
                                action = action,
                                isChallenge = status.status == STATUS_THREEDS_CHALLENGE
                            )
                        )
                    }
                }
                return false
            }
            else -> return false
        }
        return true
    }

    private fun reportFailedAttempt(id: String?, recovery: Recovery, recoveryRaw: String?) {
        if (_uiState.value.result != null) return
        if (id != null && !reportedFailures.add(id)) return
        onFailedAttempt(PayCrossFailedAttempt(id, recovery, recoveryRaw))
    }

    // WHY: no id with Pending, because the declined one would check as failed while the unanswered Pay may be paid.
    private fun declineResult(id: String, recovery: Recovery, recoveryRaw: String?): PayCrossResult =
        if (lostPay) PayCrossResult.Pending(null, PendingReason.SERVER_VERIFY)
        else PayCrossResult.Failure(id, recovery, recoveryRaw)

    private fun watchSessionExpiry(expiresAtEpochSeconds: Long) {
        sessionExpiryJob = viewModelScope.launch(dispatcher) {
            delay(expiresAtEpochSeconds * 1000 - clock())

            while (isPaymentInFlight()) delay(POLL_INTERVAL_MS)

            _uiState.update {
                if (it.result != null) it
                else it.copy(
                    isLoading = false,
                    threeDs = null,
                    result = if (mayHavePaid) {
                        PayCrossResult.Pending(transactionId, PendingReason.SERVER_VERIFY)
                    } else {
                        PayCrossResult.Failure(null, Recovery.RESTART)
                    }
                )
            }
        }
    }

    private fun isPaymentInFlight(): Boolean =
        _uiState.value.isLoading || pollJob?.isActive == true

    fun clearThreeDs() {
        _uiState.update { it.copy(threeDs = null) }
    }

    fun onThreeDsLoadFailed() {
        clearThreeDs()
        val id = transactionId ?: lastTransactionId ?: return
        viewModelScope.launch(dispatcher) {
            pollJob?.cancelAndJoin()
            val settled = try {
                handleStatus(repository.getStatus(id))
            } catch (e: IOException) {
                false
            } catch (e: HttpException) {
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!settled) {
                _uiState.update {
                    if (it.result != null) it
                    else it.copy(isLoading = false, threeDs = null, result = PayCrossResult.Pending(id, PendingReason.SERVER_VERIFY))
                }
            }
        }
    }

    fun cancelPayment() {
        if (cancelJob?.isActive == true) return
        val id = lastTransactionId
        val inChallenge = _uiState.value.threeDs?.isChallenge == true
        if (!inChallenge || id == null) {
            val outcome = if (mayHavePaid) {
                PayCrossResult.Pending(transactionId, PendingReason.SERVER_VERIFY)
            } else {
                PayCrossResult.Cancelled(id)
            }
            _uiState.update { if (it.result != null) it else it.copy(result = outcome) }
            return
        }

        _uiState.update { it.copy(isLoading = true, threeDs = null) }
        cancelJob = viewModelScope.launch(dispatcher) {
            pollJob?.cancelAndJoin()
            val outcome = try {
                resultOfCancel(repository.getStatus(id), id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PayCrossResult.Pending(id, PendingReason.SERVER_VERIFY)
            }
            _uiState.update {
                if (it.result != null) it
                else it.copy(isLoading = false, threeDs = null, result = outcome)
            }
        }
    }

    private fun resultOfCancel(status: StatusResponse, id: String): PayCrossResult = when (status.status) {
        STATUS_SUCCESS, STATUS_AUTHORIZED -> {
            unansweredPays = emptySet()
            successFrom(status)
        }
        STATUS_FAILED -> {
            val recovery = Recovery.fromString(status.recovery)
            if (recovery == Recovery.VERIFY_BEFORE_RETRY) {
                PayCrossResult.Pending(transactionId = id, reason = PendingReason.SERVER_VERIFY)
            } else {
                reportFailedAttempt(id, recovery, status.recovery)
                transactionId = null
                declineResult(id, recovery, status.recovery)
            }
        }
        else -> if (status.status.startsWith(STATUS_THREEDS_PREFIX) && !lostPay) {
            PayCrossResult.Cancelled(id)
        } else {
            PayCrossResult.Pending(id, PendingReason.SERVER_VERIFY)
        }
    }

    companion object {
        private const val KEY_TRANSACTION_ID = "transaction_id"
        private const val KEY_LAST_TRANSACTION_ID = "last_transaction_id"
        private const val KEY_EARLIER_SHEET_TRANSACTION_ID = "earlier_sheet_transaction_id"
        private const val KEY_UNANSWERED_PAYS = "unanswered_pays"
        private const val KEY_GOOGLE_PAY_FIELDS = "google_pay_field_values"
        private const val KEY_UNANSWERED_KEY = "unanswered_idempotency_key"

        private const val MAX_SUBMIT_ATTEMPTS = 5
        private const val HTTP_CONFLICT = 409
        private val CODES_BEFORE_KEY_LOOKUP = setOf(401, 403, 429)
        private const val REPLACED_PAY = "replaced_pay"
        private const val POLL_DEADLINE_MS = 8 * 60 * 1000L

        private const val POLL_INTERVAL_MS = 2000L
        private const val FAST_POLL_INTERVAL_MS = 1000L
        private const val FAST_POLL_WINDOW_MS = 15_000L

        private fun pollIntervalMs(elapsedMs: Long): Long =
            if (elapsedMs < FAST_POLL_WINDOW_MS) FAST_POLL_INTERVAL_MS else POLL_INTERVAL_MS

        private val REMOVE_CARD_ERROR = UiText.Resource(R.string.paycross_remove_card_failed)
        private val PAYMENT_FAILED = UiText.Resource(R.string.paycross_error_payment_failed)
        private val SUBMISSION_FAILED = UiText.Resource(R.string.paycross_error_submission_failed)

        private const val STATUS_SUCCESS = "success"
        private const val STATUS_AUTHORIZED = "authorized"
        private const val STATUS_FAILED = "failed"
        private const val STATUS_THREEDS_PREFIX = "threeds_"
        private const val STATUS_THREEDS_FINGERPRINT = "threeds_fingerprint"
        private const val STATUS_THREEDS_CHALLENGE = "threeds_challenge"
    }
}
