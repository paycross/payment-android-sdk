package com.paycross.sdk.internal.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.internal.api.JwtClaims
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardFormSavedStateTest {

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

    @Before
    fun setUp() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
    }

    @Test
    fun cardNumberExpiryAndNameAreNotRestoredFromSavedState() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CardFormScreen(
                claims = claims,
                sessionData = null,
                onSubmit = { _, _ -> }
            )
        }
        compose.onNodeWithTag(TestTags.CARD_NUMBER).performTextInput("4111111111111111")
        compose.onNodeWithTag(TestTags.EXPIRY).performTextInput("1230")
        compose.onNodeWithTag(TestTags.CARDHOLDER_NAME).performTextInput("JOHN DOE")

        restoration.emulateSavedInstanceStateRestore()

        val restored = listOf(TestTags.CARD_NUMBER, TestTags.EXPIRY, TestTags.CARDHOLDER_NAME)
            .associateWith { editableText(it) }
        assertEquals(
            mapOf(TestTags.CARD_NUMBER to "", TestTags.EXPIRY to "", TestTags.CARDHOLDER_NAME to ""),
            restored
        )
    }

    private fun editableText(tag: String): String? =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
}
