package com.paycross.sdk.internal.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.paycross.sdk.PayCross
import com.paycross.sdk.PayCrossEnvironment
import com.paycross.sdk.R
import com.paycross.sdk.internal.api.JwtClaims
import com.paycross.sdk.internal.api.models.FieldDefinition
import com.paycross.sdk.internal.api.models.FieldGroup
import com.paycross.sdk.internal.api.models.SaveCardConfig
import com.paycross.sdk.internal.api.models.SavedCard
import com.paycross.sdk.internal.api.models.SavedCardsConfig
import com.paycross.sdk.internal.api.models.SessionData
import com.paycross.sdk.internal.util.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class CardFormAccessibilityContractTest {

    @get:Rule
    val compose = createComposeRule()

    private val english = InstrumentationRegistry.getInstrumentation()
        .targetContext
        .localizedResources(Locale.ENGLISH)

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

    private val mastercard = visa.copy(
        uuid = "card-2",
        maskedPan = "555544******4444",
        cardBrand = "mastercard"
    )

    private val merchantGroups = listOf(
        FieldGroup(
            key = "customer_info",
            label = "Your details",
            fields = listOf(
                field("email", "email", "Email address", required = true),
                field("phone", "tel", "Phone number", required = false)
            )
        )
    )

    private val optInGroup = FieldGroup(
        key = "marketing",
        label = "Offers",
        optIn = true,
        fields = listOf(field("newsletter", "text", "Newsletter address", required = false))
    )

    private val locale = mutableStateOf("en")

    private val form = mutableStateOf(Form(sessionData()))

    @Before
    fun setUp() {
        PayCross.init(environment = PayCrossEnvironment.STAGING)
    }

    @Test
    fun everyControlsSpokenNameContainsTheLabelItShows() {
        setContent()
        val newCard = Form(sessionData(groups = merchantGroups, saveCard = true))
        val savedCard = Form(
            sessionData(saved = listOf(visa), allowRemoval = true, groups = merchantGroups),
            selected = "card-1"
        )
        listOf(Pair(newCard, 8), Pair(savedCard, 7)).forEach { (formCase, expected) ->
            listOf("en", "fr").forEach { language ->
                compose.runOnIdle {
                    form.value = formCase
                    locale.value = language
                }
                compose.waitForIdle()
                val controls = interactiveNodes()
                assertEquals("$language controls", expected, controls.size)
                controls.forEach { assertSpokenNameShowsItsLabels(it, language) }
            }
        }
    }

    @Test
    fun aRequiredCardFieldSaysItIsRequiredAndShowsItsError() {
        setContent()
        val cases = listOf(
            Pair(
                Form(sessionData()),
                listOf(TestTags.CARD_NUMBER, TestTags.EXPIRY, TestTags.CVV, TestTags.CARDHOLDER_NAME)
            ),
            Pair(Form(sessionData(saved = listOf(visa)), selected = "card-1"), listOf(TestTags.CVV))
        )
        cases.forEach { (formCase, tags) ->
            compose.runOnIdle {
                form.value = formCase
                locale.value = "en"
            }
            compose.waitForIdle()
            compose.onNodeWithTag(TestTags.PAY_BUTTON).performClick()
            compose.waitForIdle()
            tags.forEach { tag ->
                val config = compose.onNodeWithTag(tag).fetchSemanticsNode().config
                assertEquals(
                    "$tag state",
                    english.getString(R.string.paycross_field_required_state),
                    config.getOrNull(SemanticsProperties.StateDescription)
                )
                assertNotNull("$tag error", config.getOrNull(SemanticsProperties.Error))
            }
            compose.runOnIdle { locale.value = "fr" }
            compose.waitForIdle()
            tags.forEach { tag ->
                assertEquals(
                    "$tag state in French",
                    "Obligatoire",
                    compose.onNodeWithTag(tag).fetchSemanticsNode().config
                        .getOrNull(SemanticsProperties.StateDescription)
                )
            }
        }
    }

    @Test
    fun savedCardsAndTheNewCardEntryAreOneRadioGroup() {
        form.value = Form(sessionData(saved = listOf(visa, mastercard)), selected = "card-1")
        setContent()
        assertOnlySelected(TestTags.savedCard("card-1"))
        compose.onNodeWithTag(TestTags.savedCard("card-2")).performClick()
        compose.waitForIdle()
        assertOnlySelected(TestTags.savedCard("card-2"))
        compose.onNodeWithTag(TestTags.USE_NEW_CARD).performClick()
        compose.waitForIdle()
        assertOnlySelected(TestTags.USE_NEW_CARD)
    }

    @Test
    fun theFormReadsTopToBottomInVisualOrder() {
        form.value = Form(
            sessionData(saved = listOf(visa), saveCard = true, groups = merchantGroups),
            error = UiText.Resource(R.string.paycross_error_payment_failed)
        )
        setContent(host = Modifier.requiredSize(360.dp, 2400.dp))
        val expected = listOf(
            TestTags.AMOUNT,
            TestTags.SAVED_CARDS,
            TestTags.CARD_NUMBER,
            TestTags.EXPIRY,
            TestTags.CVV,
            TestTags.CARDHOLDER_NAME,
            TestTags.SAVE_CARD,
            "Your details",
            TestTags.field("customer_info", "email"),
            TestTags.ERROR_BANNER,
            TestTags.PAY_BUTTON
        )
        val walked = compose.onRoot().fetchSemanticsNode().walk().filter { it.label() in expected }
        assertEquals("tree order", expected, walked.map { it.label() })
        val visual = walked.sortedWith(
            compareBy<SemanticsNode>({ it.positionInRoot.y }, { it.positionInRoot.x })
        )
        assertEquals("visual order", expected, visual.map { it.label() })
    }

    @Test
    fun onlyTheAmountAndTheGroupTitlesAreHeadings() {
        form.value = Form(sessionData(groups = merchantGroups + optInGroup))
        setContent()
        val headings = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
            useUnmergedTree = true
        ).fetchSemanticsNodes().map { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
        }
        assertEquals(listOf("€12.34", "Your details"), headings)
    }

    @Test
    fun aPaymentErrorIsAnnouncedOnceWhileFourFieldErrorsShow() {
        form.value = Form(sessionData(), error = UiText.Resource(R.string.paycross_error_payment_failed))
        setContent()
        compose.onNodeWithTag(TestTags.PAY_BUTTON).performClick()
        compose.waitForIdle()
        listOf(TestTags.CARD_NUMBER, TestTags.EXPIRY, TestTags.CVV, TestTags.CARDHOLDER_NAME).forEach { tag ->
            assertNotNull(
                "$tag error",
                compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
            )
        }
        val regions = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals("live regions", 1, regions.size)
        assertEquals(
            TestTags.ERROR_BANNER,
            regions.single().config.getOrNull(SemanticsProperties.TestTag)
        )
        assertEquals(
            LiveRegionMode.Polite,
            regions.single().config.getOrNull(SemanticsProperties.LiveRegion)
        )
    }

    @Test
    fun showingThePaymentErrorDoesNotMoveFocus() {
        setContent()
        compose.onNodeWithTag(TestTags.CARD_NUMBER).performClick().assertIsFocused()
        compose.runOnIdle {
            form.value = form.value.copy(error = UiText.Resource(R.string.paycross_error_payment_failed))
        }
        compose.waitForIdle()
        compose.onNodeWithTag(TestTags.ERROR_BANNER).assertIsDisplayed()
        compose.onNodeWithTag(TestTags.CARD_NUMBER).assertIsFocused()
        val banner = compose.onNodeWithTag(TestTags.ERROR_BANNER).fetchSemanticsNode().config
        assertFalse("banner is focused", banner.getOrNull(SemanticsProperties.Focused) == true)
    }

    @Test
    fun everyControlIsAtLeast48DpTallAndWide() {
        setContent()
        val minimum = with(compose.density) { 48.dp.roundToPx() }
        listOf(Pair(null, 11), Pair("card-1", 7)).forEach { (selected, expected) ->
            compose.runOnIdle {
                form.value = Form(
                    sessionData(saved = listOf(visa), allowRemoval = true, saveCard = true, groups = merchantGroups),
                    selected = selected
                )
            }
            compose.waitForIdle()
            val controls = interactiveNodes()
            assertEquals("controls for $selected", expected, controls.size)
            controls.forEach { node ->
                assertTrue(
                    "${node.label()} is ${node.sizeInDp()}, under 48 dp",
                    node.size.width >= minimum && node.size.height >= minimum
                )
            }
        }
    }

    @Test
    fun nothingIsClippedAtTwiceTheTextSize() {
        setContent(fontScale = 2f)
        listOf(
            Form(
                sessionData(groups = merchantGroups, saveCard = true),
                error = UiText.Resource(R.string.paycross_error_payment_failed)
            ),
            Form(sessionData(saved = listOf(visa), allowRemoval = true), selected = "card-1")
        ).forEachIndexed { index, formCase ->
            compose.runOnIdle { form.value = formCase }
            compose.waitForIdle()
            var checked = 0
            compose.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true
            ).fetchSemanticsNodes().forEach { node ->
                val editable = node.config.contains(SemanticsProperties.EditableText)
                val layouts = mutableListOf<TextLayoutResult>()
                val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
                action?.invoke(layouts)
                layouts.forEach { layout ->
                    checked++
                    val numbers = "layout size ${layout.size.width}x${layout.size.height}, " +
                        "multiParagraph ${layout.multiParagraph.width}x${layout.multiParagraph.height}, " +
                        "constraints ${layout.layoutInput.constraints}, " +
                        "maxLines ${layout.layoutInput.maxLines}, " +
                        "softWrap ${layout.layoutInput.softWrap}, " +
                        "overflow ${layout.layoutInput.overflow}, " +
                        "boundsInRoot ${node.boundsInRoot}"
                    for (i in 0 until layout.lineCount) {
                        if (!editable) {
                            assertTrue(
                                "${node.describe()} line $i is drawn past its right edge ($numbers)",
                                layout.getLineRight(i) <= layout.size.width + 1f
                            )
                            assertTrue(
                                "${node.describe()} line $i is drawn past its left edge ($numbers)",
                                layout.getLineLeft(i) >= -1f
                            )
                        }
                        assertFalse("${node.describe()} line $i is ellipsized ($numbers)", layout.isLineEllipsized(i))
                    }
                    assertTrue(
                        "${node.describe()} text is drawn past its bottom edge ($numbers)",
                        layout.getLineBottom(layout.lineCount - 1) <= layout.size.height + 1f
                    )
                }
            }
            assertTrue("form case $index checked no text layouts", checked > 0)
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val pay = compose.onNodeWithTag(TestTags.PAY_BUTTON).fetchSemanticsNode().boundsInRoot
            assertTrue("pay button $pay lies outside $root", inside(pay, root))
        }
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test
    fun theSelectedSavedCardShowsAMarkThatIsNotOnlyAColour() {
        form.value = Form(sessionData(saved = listOf(visa)), selected = "card-1")
        setContent()
        val density = compose.density.density
        val cutoff = with(compose.density) { 28.dp.roundToPx() }
        val selected = compose.onNodeWithTag(TestTags.savedCard("card-1")).captureToImage().toPixelMap()
        val unselected = compose.onNodeWithTag(TestTags.USE_NEW_CARD).captureToImage().toPixelMap()
        val difference = markPixels(selected, cutoff) - markPixels(unselected, cutoff)
        val required = (20 * density * density).toInt()
        assertTrue("selected mark adds $difference pixels, needs $required", difference >= required)
    }

    private data class Form(
        val session: SessionData,
        val selected: String? = null,
        val error: UiText? = null
    )

    private fun field(name: String, type: String, label: String, required: Boolean) = FieldDefinition(
        name = name,
        type = type,
        label = label,
        placeholder = null,
        required = required,
        readonly = false,
        value = null,
        condition = null,
        options = null,
        validation = null
    )

    private fun sessionData(
        saved: List<SavedCard> = emptyList(),
        allowRemoval: Boolean = false,
        groups: List<FieldGroup> = emptyList(),
        saveCard: Boolean = false
    ) = SessionData(
        locale = null,
        returnUrl = null,
        successUrl = null,
        fieldGroups = groups,
        merchantCountry = null,
        saveCardConfig = if (saveCard) SaveCardConfig(usage = null) else null,
        savedCards = saved,
        savedCardsConfig = SavedCardsConfig(allowRemoval = allowRemoval, preselect = false),
        wallets = null,
        accountFunding = null,
        googlePay = null
    )

    private fun setContent(host: Modifier? = null, fontScale: Float = 1f) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale)
            ) {
                PayCrossLocalization(sessionLocale = locale.value, merchantLocale = null) {
                    if (host == null) {
                        CardForm()
                    } else {
                        Box(host) { CardForm() }
                    }
                }
            }
        }
    }

    @Composable
    private fun CardForm() {
        val current = form.value
        CardFormScreen(
            claims = claims,
            sessionData = current.session,
            selectedSavedCardUuid = current.selected,
            error = current.error,
            onSavedCardSelected = { form.value = form.value.copy(selected = it) },
            onSubmit = { _, _ -> }
        )
    }

    private fun interactiveNodes(): List<SemanticsNode> = compose.onAllNodes(
        SemanticsMatcher("has a click or text action") { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null ||
                node.config.getOrNull(SemanticsActions.SetText) != null
        }
    ).fetchSemanticsNodes()

    private fun assertOnlySelected(selectedTag: String) {
        listOf(TestTags.savedCard("card-1"), TestTags.savedCard("card-2"), TestTags.USE_NEW_CARD).forEach { tag ->
            val config = compose.onNodeWithTag(tag).fetchSemanticsNode().config
            assertEquals("$tag role", Role.RadioButton, config.getOrNull(SemanticsProperties.Role))
            assertEquals("$tag selected", tag == selectedTag, config.getOrNull(SemanticsProperties.Selected))
        }
    }

    private val contentDescribedFields = setOf(TestTags.CARD_NUMBER, TestTags.EXPIRY, TestTags.CVV, TestTags.CARDHOLDER_NAME)

    private fun assertSpokenNameShowsItsLabels(node: SemanticsNode, language: String) {
        val name = node.spokenName()
        assertTrue("$language ${node.label()} has a blank name", name.isNotBlank())
        if (node.config.getOrNull(SemanticsProperties.TestTag).orEmpty() in contentDescribedFields) {
            assertTrue(
                "$language ${node.label()} has no contentDescription",
                node.config.contains(SemanticsProperties.ContentDescription)
            )
        }
        node.visibleTexts().forEach { text ->
            assertTrue(
                "$language ${node.label()} name '$name' does not contain '$text'",
                name.contains(text, ignoreCase = true)
            )
        }
    }

    private fun SemanticsNode.spokenName(): String {
        val description = config.getOrNull(SemanticsProperties.ContentDescription)
        return description?.joinToString(" ")
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    }

    private fun SemanticsNode.visibleTexts(): List<String> {
        val error = config.getOrNull(SemanticsProperties.Error)
        return config.getOrNull(SemanticsProperties.Text).orEmpty()
            .map { it.text.removeSuffix(" *") }
            .filter { it.isNotBlank() && it != error }
    }

    private fun SemanticsNode.label(): String {
        config.getOrNull(SemanticsProperties.TestTag)?.let { return it }
        if (!config.contains(SemanticsProperties.Heading)) return ""
        return config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    }

    private fun SemanticsNode.describe(): String {
        val tag = config.getOrNull(SemanticsProperties.TestTag).orEmpty()
        val text = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        val description = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        return "tag '$tag' text '$text' description '$description'"
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.sizeInDp(): String = with(compose.density) {
        "${size.width.toDp()} x ${size.height.toDp()}"
    }

    private fun inside(inner: Rect, outer: Rect): Boolean =
        inner.left >= outer.left && inner.top >= outer.top &&
            inner.right <= outer.right && inner.bottom <= outer.bottom

    private fun markPixels(map: PixelMap, cutoff: Int): Int {
        val backdrop = map[0, 0]
        var count = 0
        for (x in 0 until minOf(cutoff, map.width)) {
            for (y in 0 until map.height) {
                val pixel = map[x, y]
                if (abs(pixel.red - backdrop.red) > 0.1f ||
                    abs(pixel.green - backdrop.green) > 0.1f ||
                    abs(pixel.blue - backdrop.blue) > 0.1f
                ) {
                    count++
                }
            }
        }
        return count
    }
}
