package com.paycross.sdk.internal.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.ui.components.SavedCardSelector
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InFlightLockTest {

    @get:Rule
    val compose = createComposeRule()

    private val claims = JwtClaims(
        sessionId = "session-123",
        merchantId = "merchant-456",
        customerId = "customer-1",
        brandingId = null,
        amount = 9999,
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
    fun newCardFieldsCannotBeEditedWhileAPaymentIsInFlight() {
        renderForm(isLoading = true)

        compose.onNodeWithTag(TestTags.CARD_NUMBER).assertIsNotEnabled()
        compose.onNodeWithTag(TestTags.EXPIRY).assertIsNotEnabled()
        compose.onNodeWithTag(TestTags.CVV).assertIsNotEnabled()
        compose.onNodeWithTag(TestTags.CARDHOLDER_NAME).assertIsNotEnabled()
    }

    @Test
    fun newCardFieldsCanBeEditedBeforeAPaymentStarts() {
        renderForm(isLoading = false)

        compose.onNodeWithTag(TestTags.CARD_NUMBER).assertIsEnabled()
        compose.onNodeWithTag(TestTags.CVV).assertIsEnabled()
    }

    @Test
    fun savedCardRowsCannotBeChosenWhileAPaymentIsInFlight() {
        compose.setContent {
            SavedCardSelector(
                savedCards = listOf(visa),
                selectedCard = visa,
                enabled = false,
                onCardSelected = {}
            )
        }

        compose.onNodeWithTag(TestTags.savedCard("card-1")).assertIsNotEnabled()
        compose.onNodeWithTag(TestTags.USE_NEW_CARD).assertIsNotEnabled()
    }

    private fun renderForm(isLoading: Boolean) {
        compose.setContent {
            CardFormScreen(
                claims = claims,
                sessionData = null,
                isLoading = isLoading,
                onSubmit = { _, _ -> }
            )
        }
    }
}
