package com.paycross.sdk.internal.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.paycross.sdk.PayCross
import com.paycross.sdk.R
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.ui.components.CardNumberField
import com.paycross.sdk.internal.ui.components.CardholderNameField
import com.paycross.sdk.internal.ui.components.CvvField
import com.paycross.sdk.internal.ui.components.ExpiryField
import com.paycross.sdk.internal.ui.components.FieldGroupsSection
import com.paycross.sdk.internal.ui.components.GooglePaySection
import com.paycross.sdk.internal.ui.components.SavedCardSelector
import com.paycross.sdk.internal.ui.theme.LocalPayCrossAppearance
import com.paycross.sdk.internal.util.Amounts
import com.paycross.sdk.internal.util.UiText
import com.paycross.sdk.internal.validation.CardType
import com.paycross.sdk.internal.validation.CardValidator
import com.paycross.sdk.internal.validation.FieldGroupLogic
import com.paycross.sdk.internal.wallet.GooglePayRequests

private val PAY_BUTTON_MIN_HEIGHT = 56.dp

// A non-zero minimum defeats OutlinedTextFieldDefaults.MinWidth (280dp), which otherwise applies to a zero minimum.
private val SAVED_CARD_CVV_MIN_WIDTH = 100.dp

private const val EXPIRY_MIN_LENGTH = 4
private const val EXPIRY_MONTH_END = 2
private const val YEAR_PREFIX = "20"

internal data class CardFormData(
    val cardholderName: String?,
    val pan: String?,
    val expireMonth: String?,
    val expireYear: String?,
    val cvv: String,
    val savedUuid: String?,
    val saveCard: Boolean
)

@Composable
internal fun CardFormScreen(
    claims: JwtClaims,
    sessionData: SessionData?,
    modifier: Modifier = Modifier,
    selectedSavedCardUuid: String? = null,
    isLoading: Boolean = false,
    error: UiText? = null,
    googlePayAvailable: Boolean = false,
    cardEntry: CardEntry? = null,
    onSavedCardSelected: (String?) -> Unit = {},
    onSavedCardRemoved: (String) -> Unit = {},
    onCardEntryChange: (CardEntry) -> Unit = {},
    onGooglePay: (Map<String, Map<String, String>>) -> Unit = {},
    onSubmit: (CardFormData, Map<String, Map<String, String>>) -> Unit
) {
    val savedCards = sessionData?.savedCards ?: emptyList()
    val canSaveCard = sessionData?.saveCardConfig != null
    val fieldGroups = sessionData?.fieldGroups ?: emptyList()

    val prefill = PayCross.requireConfig().effectiveTestPrefill()
    var cardNumber by rememberSaveable { mutableStateOf(cardEntry?.number ?: prefill?.pan.orEmpty()) }
    var expiry by rememberSaveable {
        mutableStateOf(cardEntry?.expiry ?: prefill?.let { it.expireMonth + it.expireYear.takeLast(2) }.orEmpty())
    }
    // Not rememberSaveable: saved state outlives the process, and PCI DSS 3.3.1 forbids keeping the CVV after authorization.
    var cvv by remember { mutableStateOf(prefill?.cvv.orEmpty()) }
    var cardholderName by rememberSaveable {
        mutableStateOf(cardEntry?.cardholderName ?: prefill?.cardholderName.orEmpty())
    }
    var saveCard by rememberSaveable { mutableStateOf(prefill?.saveCard ?: false) }
    var showCardErrors by rememberSaveable { mutableStateOf(false) }
    var showFieldErrors by rememberSaveable { mutableStateOf(false) }
    var fieldValuesFlat by rememberSaveable {
        mutableStateOf(flattenValues(FieldGroupLogic.initialValues(fieldGroups)))
    }
    // A list, not a Set: saved instance state is a Bundle, which cannot hold a Set.
    var optedInList by rememberSaveable { mutableStateOf(ArrayList<String>()) }

    val fieldValues = remember(fieldValuesFlat) { unflattenValues(fieldValuesFlat) }
    val optedInGroups = remember(optedInList) { optedInList.toSet() }
    val selectedSavedCard by remember(selectedSavedCardUuid, savedCards) {
        derivedStateOf { savedCards.find { it.uuid == selectedSavedCardUuid } }
    }
    val isNewCard = selectedSavedCard == null
    val cardType = CardType.detect(cardNumber)
    val cvvCardType = cvvCardType(isNewCard, cardType, selectedSavedCard)
    val formattedAmount = Amounts.formatMinor(claims.amount, claims.currency, pcFormattingLocale)

    var cvvOwnerUuid by remember { mutableStateOf(selectedSavedCardUuid) }
    // A removal the server confirmed drops the selected card, so the typed CVV is dropped with it; a failed removal keeps it.
    LaunchedEffect(selectedSavedCardUuid, savedCards) {
        val previousOwner = cvvOwnerUuid
        if (previousOwner != null &&
            previousOwner != selectedSavedCardUuid &&
            savedCards.none { it.uuid == previousOwner }
        ) {
            cvv = ""
        }
        cvvOwnerUuid = selectedSavedCardUuid
    }

    LaunchedEffect(cardNumber, expiry, cardholderName) {
        onCardEntryChange(CardEntry(cardNumber, expiry, cardholderName))
    }

    val validation = validateForm(
        isNewCard = isNewCard,
        cardNumber = cardNumber,
        expiry = expiry,
        cvv = cvv,
        cardholderName = cardholderName,
        cvvCardType = cvvCardType
    )
    val language = LocalPayCrossLanguage.current
    val fieldGroupErrors = remember(fieldGroups, fieldValuesFlat, optedInList, language) {
        FieldGroupLogic.validate(fieldGroups, unflattenValues(fieldValuesFlat), language, optedInGroups)
            .associate { "${it.groupKey}|${it.fieldName}" to it.message }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AmountHeader(amount = formattedAmount)

            if (googlePayAvailable) {
                GooglePaySection(
                    allowedPaymentMethodsJson = remember(claims, sessionData) {
                        GooglePayRequests.buildAllowedPaymentMethods(claims, sessionData).toString()
                    },
                    enabled = !isLoading,
                    onClick = {
                        showFieldErrors = true
                        if (!isLoading && fieldGroupErrors.isEmpty()) {
                            onGooglePay(
                                FieldGroupLogic.submissionValues(fieldGroups, fieldValues, optedInGroups)
                            )
                        }
                    }
                )
            }

            if (savedCards.isNotEmpty()) {
                SavedCardSelector(
                    savedCards = savedCards,
                    selectedCard = selectedSavedCard,
                    allowRemoval = sessionData?.allowsSavedCardRemoval == true,
                    enabled = !isLoading,
                    onCardSelected = { picked ->
                        cvv = cvvAfterCardSelection(selectedSavedCardUuid, picked?.uuid, cvv)
                        showCardErrors = false
                        onSavedCardSelected(picked?.uuid)
                    },
                    onCardRemoved = onSavedCardRemoved
                )
            }

            if (isNewCard) {
                NewCardForm(
                    cardNumber = cardNumber,
                    expiry = expiry,
                    cvv = cvv,
                    cardholderName = cardholderName,
                    cardType = cardType,
                    saveCard = saveCard,
                    canSaveCard = canSaveCard,
                    showErrors = showCardErrors,
                    validation = validation,
                    locked = isLoading,
                    onCardNumberChange = { cardNumber = it },
                    onExpiryChange = { expiry = it },
                    onCvvChange = { cvv = it },
                    onCardholderNameChange = { cardholderName = it },
                    onSaveCardChange = { saveCard = it }
                )
            } else {
                SavedCardCvvInput(
                    savedCard = selectedSavedCard,
                    cvvCardType = cvvCardType,
                    cvv = cvv,
                    showErrors = showCardErrors,
                    isCvvValid = validation.isCvvValid,
                    locked = isLoading,
                    onCvvChange = { cvv = it }
                )
            }

            if (fieldGroups.isNotEmpty()) {
                FieldGroupsSection(
                    groups = fieldGroups,
                    values = fieldValues,
                    errors = if (showFieldErrors) fieldGroupErrors else emptyMap(),
                    optedInGroups = optedInGroups,
                    locked = isLoading,
                    onOptInChange = { group, optedIn ->
                        optedInList = ArrayList(
                            if (optedIn) optedInGroups + group else optedInGroups - group
                        )
                    },
                    onValueChange = { group, field, value ->
                        fieldValuesFlat = HashMap(fieldValuesFlat).apply { put("$group|$field", value) }
                    }
                )
            }
        }

        error?.let { ErrorMessage(message = it) }

        Spacer(modifier = Modifier.height(16.dp))

        PayButton(
            amount = formattedAmount,
            isLoading = isLoading,
            onClick = {
                showFieldErrors = true
                val click = payClick(validation.isValid && fieldGroupErrors.isEmpty(), cvv)
                if (click.submit) {
                    onSubmit(
                        buildFormData(isNewCard, selectedSavedCard, cardNumber, expiry, cvv, cardholderName, saveCard),
                        FieldGroupLogic.submissionValues(fieldGroups, fieldValues, optedInGroups)
                    )
                }
                cvv = click.cvv
                showCardErrors = click.showCardErrors
            }
        )
    }
}

@Composable
private fun AmountHeader(amount: String) {
    Text(
        text = amount,
        style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.AMOUNT)
            .semantics { heading() },
        textAlign = TextAlign.Center
    )
}

@Composable
private fun NewCardForm(
    cardNumber: String,
    expiry: String,
    cvv: String,
    cardholderName: String,
    cardType: CardType,
    saveCard: Boolean,
    canSaveCard: Boolean,
    showErrors: Boolean,
    locked: Boolean,
    validation: FormValidation,
    onCardNumberChange: (String) -> Unit,
    onExpiryChange: (String) -> Unit,
    onCvvChange: (String) -> Unit,
    onCardholderNameChange: (String) -> Unit,
    onSaveCardChange: (Boolean) -> Unit
) {
    CardNumberField(
        value = cardNumber,
        error = cardFieldError(showErrors, validation.isCardNumberValid, R.string.paycross_card_number_invalid),
        locked = locked,
        onValueChange = onCardNumberChange
    )

    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ExpiryField(
            value = expiry,
            error = cardFieldError(showErrors, validation.isExpiryValid, R.string.paycross_expiry_invalid),
            locked = locked,
            onValueChange = onExpiryChange,
            modifier = Modifier.weight(1f)
        )
        CvvField(
            value = cvv,
            cardType = cardType,
            error = cardFieldError(showErrors, validation.isCvvValid, R.string.paycross_cvv_invalid),
            locked = locked,
            onValueChange = onCvvChange,
            modifier = Modifier.weight(1f)
        )
    }

    CardholderNameField(
        value = cardholderName,
        error = cardFieldError(showErrors, validation.isNameValid, R.string.paycross_cardholder_name_invalid),
        locked = locked,
        onValueChange = onCardholderNameChange
    )

    if (canSaveCard) {
        SaveCardCheckbox(checked = saveCard, locked = locked, onCheckedChange = onSaveCardChange)
    }
}

@Composable
private fun cardFieldError(showErrors: Boolean, valid: Boolean, @StringRes message: Int): String? =
    if (showsCardFieldError(showErrors, valid)) pcStringResource(message) else null

internal fun showsCardFieldError(showErrors: Boolean, valid: Boolean): Boolean = showErrors && !valid

@Composable
private fun SaveCardCheckbox(checked: Boolean, locked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MIN_TOUCH_TARGET)
            .toggleable(
                value = checked,
                enabled = !locked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange
            )
            .testTag(TestTags.SAVE_CARD)
    ) {
        Checkbox(checked = checked, enabled = !locked, onCheckedChange = null)
        Text(pcStringResource(R.string.paycross_save_this_card))
    }
}

@Composable
private fun SavedCardCvvInput(
    savedCard: SavedCard?,
    cvvCardType: CardType,
    cvv: String,
    showErrors: Boolean,
    isCvvValid: Boolean,
    locked: Boolean,
    onCvvChange: (String) -> Unit
) {
    Text(
        pcStringResource(
            R.string.paycross_saved_card_cvv_prompt,
            savedCard?.maskedPan.orEmpty()
        )
    )
    CvvField(
        value = cvv,
        cardType = cvvCardType,
        error = cardFieldError(showErrors, isCvvValid, R.string.paycross_cvv_invalid),
        locked = locked,
        onValueChange = onCvvChange,
        modifier = Modifier.widthIn(min = SAVED_CARD_CVV_MIN_WIDTH)
    )
}

@Composable
private fun ErrorMessage(message: UiText) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(TestTags.ERROR_BANNER)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .size(16.dp)
                .testTag(TestTags.ERROR_BANNER_ICON)
        )
        Text(
            text = pcStringResource(message),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
internal fun PayButton(
    amount: String,
    isLoading: Boolean,
    onClick: () -> Unit
) {
    val button = LocalPayCrossAppearance.current?.primaryButton
    val label = pcStringResource(R.string.paycross_pay_amount, amount)
    Button(
        onClick = onClick,
        enabled = !isLoading,
        shape = button?.cornerRadius?.let(::RoundedCornerShape) ?: ButtonDefaults.shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = button?.background ?: Color.Unspecified,
            contentColor = button?.textColor ?: Color.Unspecified,
            disabledContainerColor = button?.disabledBackground ?: Color.Unspecified,
            disabledContentColor = button?.disabledTextColor ?: Color.Unspecified
        ),
        // A minimum height, not a fixed one: the label must grow with the platform's accessibility font sizes.
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = button?.height ?: PAY_BUTTON_MIN_HEIGHT)
            .testTag(TestTags.PAY_BUTTON)
            .then(
                if (isLoading) Modifier.semantics { contentDescription = label } else Modifier
            )
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = LocalContentColor.current
            )
        } else {
            Text(label)
        }
    }
}

internal data class FormValidation(
    val isCardNumberValid: Boolean,
    val isExpiryValid: Boolean,
    val isCvvValid: Boolean,
    val isNameValid: Boolean
) {
    val isValid: Boolean
        get() = isCardNumberValid && isExpiryValid && isCvvValid && isNameValid
}

internal fun cvvCardType(
    isNewCard: Boolean,
    enteredCardType: CardType,
    savedCard: SavedCard?
): CardType = if (isNewCard) enteredCardType else CardType.fromBrand(savedCard?.cardBrand)

// A CVV belongs to the card it was typed for, so any change of card drops it; carrying it across would send a new card's CVV with a stored card's token.
internal fun cvvAfterCardSelection(
    selectedUuid: String?,
    pickedUuid: String?,
    cvv: String
): String = if (selectedUuid == pickedUuid) cvv else ""

internal data class PayClick(val submit: Boolean, val cvv: String, val showCardErrors: Boolean)

// WHY: the CVV is wiped once sent, and the form stays composed behind the loader, so errors are reset with it or the wiped CVV shows as invalid.
internal fun payClick(isFormValid: Boolean, cvv: String): PayClick =
    if (isFormValid) {
        PayClick(submit = true, cvv = "", showCardErrors = false)
    } else {
        PayClick(submit = false, cvv = cvv, showCardErrors = true)
    }

internal fun validateForm(
    isNewCard: Boolean,
    cardNumber: String,
    expiry: String,
    cvv: String,
    cardholderName: String,
    cvvCardType: CardType
): FormValidation {
    val isExpiryValid = !isNewCard || (expiry.length >= EXPIRY_MIN_LENGTH && CardValidator.isValidExpiry(
        expiry.substring(0, EXPIRY_MONTH_END),
        "$YEAR_PREFIX${expiry.substring(EXPIRY_MONTH_END)}"
    ))

    return FormValidation(
        isCardNumberValid = !isNewCard || CardValidator.isValidCardNumber(cardNumber),
        isExpiryValid = isExpiryValid,
        isCvvValid = CardValidator.isValidCvv(cvv, cvvCardType),
        isNameValid = !isNewCard || CardValidator.isValidCardholderName(cardholderName)
    )
}

private fun buildFormData(
    isNewCard: Boolean,
    savedCard: SavedCard?,
    cardNumber: String,
    expiry: String,
    cvv: String,
    cardholderName: String,
    saveCard: Boolean
): CardFormData {
    return if (isNewCard) {
        CardFormData(
            cardholderName = cardholderName,
            pan = cardNumber,
            expireMonth = expiry.substring(0, EXPIRY_MONTH_END),
            expireYear = "$YEAR_PREFIX${expiry.substring(EXPIRY_MONTH_END)}",
            cvv = cvv,
            savedUuid = null,
            saveCard = saveCard
        )
    } else {
        CardFormData(
            cardholderName = null,
            pan = null,
            expireMonth = null,
            expireYear = null,
            cvv = cvv,
            savedUuid = savedCard?.uuid,
            saveCard = false
        )
    }
}

private fun flattenValues(values: Map<String, Map<String, String>>): HashMap<String, String> {
    val flat = HashMap<String, String>()
    values.forEach { (group, fields) ->
        fields.forEach { (field, value) -> flat["$group|$field"] = value }
    }
    return flat
}

private fun unflattenValues(flat: Map<String, String>): Map<String, Map<String, String>> {
    val nested = mutableMapOf<String, MutableMap<String, String>>()
    flat.forEach { (key, value) ->
        val group = key.substringBefore('|')
        val field = key.substringAfter('|')
        nested.getOrPut(group) { mutableMapOf() }[field] = value
    }
    return nested
}
