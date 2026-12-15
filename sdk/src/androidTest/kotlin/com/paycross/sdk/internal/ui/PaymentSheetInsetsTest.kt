package com.paycross.sdk.internal.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.FieldDefinition
import com.paycross.sdk.internal.api.models.FieldGroup
import com.paycross.sdk.internal.api.models.SaveCardConfig
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentSheetInsetsTest {

    @get:Rule
    val compose = createComposeRule()

    private val claims = JwtClaims(
        sessionId = "session-123",
        merchantId = "merchant-456",
        customerId = "customer-1",
        brandingId = null,
        amount = 1234,
        currency = "EUR",
        expiresAt = null
    )

    @Before
    fun setUp() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
    }

    @Test
    fun payButtonStaysInsideTheSafeAreaWhenInsetsAreApplied() {
        val statusBarPx = 96
        val navigationBarPx = 144

        compose.setContent {
            PaymentSheet(insets = WindowInsets(top = statusBarPx, bottom = navigationBarPx)) {
                CardFormScreen(
                    claims = claims,
                    sessionData = sessionData(),
                    selectedSavedCardUuid = null,
                    onSubmit = { _, _ -> }
                )
            }
        }

        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val payButton = compose.onNodeWithTag(TestTags.PAY_BUTTON).fetchSemanticsNode().boundsInRoot

        assertTrue(payButton.top >= root.top + statusBarPx)
        assertTrue(payButton.bottom <= root.bottom - navigationBarPx)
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
