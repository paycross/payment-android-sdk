package com.paycross.sdk.internal.ui

import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.validation.CardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayClickCvvTest {

    @Test
    fun `a valid Pay click on a new card wipes the CVV and shows no CVV error`() {
        val click = payClick(validateNewCard(cvv = "737").isValid, cvv = "737")

        assertTrue(click.submit)
        assertEquals("", click.cvv)
        assertFalse(showsCardFieldError(click.showCardErrors, validateNewCard(click.cvv).isCvvValid))
    }

    @Test
    fun `a valid Pay click on a stored card wipes the CVV and shows no CVV error`() {
        val click = payClick(validateStoredCard(cvv = "737").isValid, cvv = "737")

        assertTrue(click.submit)
        assertEquals("", click.cvv)
        assertFalse(showsCardFieldError(click.showCardErrors, validateStoredCard(click.cvv).isCvvValid))
    }

    @Test
    fun `an invalid Pay click keeps the CVV and shows its error`() {
        val click = payClick(validateNewCard(cvv = "73").isValid, cvv = "73")

        assertFalse(click.submit)
        assertEquals("73", click.cvv)
        assertTrue(showsCardFieldError(click.showCardErrors, validateNewCard(click.cvv).isCvvValid))
    }

    private fun validateNewCard(cvv: String): FormValidation =
        validateForm(
            isNewCard = true,
            cardNumber = "4111111111111111",
            expiry = "1230",
            cvv = cvv,
            cardholderName = "JOHN DOE",
            cvvCardType = CardType.VISA
        )

    private fun validateStoredCard(cvv: String): FormValidation =
        validateForm(
            isNewCard = false,
            cardNumber = "",
            expiry = "",
            cvv = cvv,
            cardholderName = "",
            cvvCardType = cvvCardType(isNewCard = false, enteredCardType = CardType.UNKNOWN, savedCard = STORED_VISA)
        )

    private companion object {
        val STORED_VISA = SavedCard(
            uuid = "8f1c0b6e-0000-4000-8000-000000000001",
            maskedPan = "4111 11****1111",
            cardBrand = "VISA",
            expireMonth = "12",
            expireYear = "2030",
            cardholderName = "JOHN DOE"
        )
    }
}
