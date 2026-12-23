package com.paycross.sdk.internal.ui

import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.PayCrossFailedAttempt
import com.paycross.sdk.internal.FailedAttemptListeners
import com.paycross.sdk.internal.api.PayCrossApi
import com.paycross.sdk.internal.api.models.SessionResponse
import com.paycross.sdk.internal.api.models.StatusResponse
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import com.paycross.sdk.internal.api.models.SubmitCardResponse
import com.paycross.sdk.internal.repository.PaymentRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val WAIT_SECONDS = 10L

@RunWith(AndroidJUnit4::class)
class FailedAttemptDeliveryTest {

    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLTEyMyIsIm1lcmNoYW50IjoibWVyY2hhbnQtNDU2IiwiYW1vdW50Ijo5OTk5LCJjdXJyZW5jeSI6IkVVUiIsImV4cCI6NDEwMjQ0NDgwMH0.sig" // fake unsigned JWT; gitleaks:allow

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private var scenario: ActivityScenario<PaymentActivity>? = null

    @After
    fun tearDown() {
        scenario?.close()
        PaymentRepositoryOverride.create = null
        instrumentation.runOnMainSync { FailedAttemptListeners.clear() }
    }

    @Test
    fun theSheetReportsADeclineOnTheMainThread() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
        PaymentRepositoryOverride.create = { PaymentRepository(api = DeclinedApi()) }
        val delivered = CountDownLatch(1)
        var received: PayCrossFailedAttempt? = null
        var onMainLooper = false
        instrumentation.runOnMainSync {
            val owner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle get() = registry
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
            PayCross.addFailedAttemptListener(owner) {
                received = it
                onMainLooper = Looper.myLooper() == Looper.getMainLooper()
                delivered.countDown()
            }
        }

        scenario = ActivityScenario.launch(PaymentActivity.newIntent(instrumentation.targetContext, token))

        assertTrue("no failed attempt was delivered", delivered.await(WAIT_SECONDS, TimeUnit.SECONDS))
        assertEquals("tx-9", received?.transactionId)
        assertTrue("delivered off the main looper", onMainLooper)
    }

    private class DeclinedApi : PayCrossApi {
        override suspend fun getSession(sessionId: String, authorization: String?): SessionResponse =
            SessionResponse("session-123", "open", "tx-9", null)

        override suspend fun submitCard(idempotencyKey: String, request: SubmitCardRequest): SubmitCardResponse =
            throw UnsupportedOperationException()

        override suspend fun getStatus(transactionId: String): StatusResponse =
            StatusResponse("tx-9", "failed", null, null, null, "retry")

        override suspend fun deleteSavedCard(authorization: String, uuid: String): Response<Unit> =
            throw UnsupportedOperationException()
    }
}
