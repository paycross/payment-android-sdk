package com.paycross.sdk

import androidx.annotation.ColorInt
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.LifecycleOwner
import com.paycross.sdk.internal.FailedAttemptListeners
import com.paycross.sdk.internal.api.ApiClient
import com.paycross.sdk.internal.api.ClientIdentity

internal data class PayCrossConfig(
    val environment: PayCrossEnvironment,
    @ColorInt val brandColor: Int?,
    val testCardPrefill: TestCardPrefill? = null,
    val googlePayMerchantId: String? = null,
    val appearance: PayCrossAppearance? = null,
    val locale: String? = null
) {
    internal fun effectiveTestPrefill(): TestCardPrefill? =
        testCardPrefill.takeIf { environment != PayCrossEnvironment.PRODUCTION }

    internal fun effectiveAppearance(): PayCrossAppearance? =
        appearance ?: brandColor?.let(PayCrossAppearance::brand)
}

/**
 * Test card details that prefill the card form. Ignored in [PayCrossEnvironment.PRODUCTION].
 *
 * @property expireYear Four-digit year, e.g. "2028".
 */
data class TestCardPrefill(
    val cardholderName: String = "",
    val pan: String = "",
    val expireMonth: String = "",
    val expireYear: String = "",
    val cvv: String = "",
    val saveCard: Boolean = false
)

/**
 * Entry point for the PayCross SDK. Call [init] before any other use:
 * ```
 * PayCross.init(environment = PayCrossEnvironment.PRODUCTION)
 * ```
 */
object PayCross {
    @Volatile
    private var config: PayCrossConfig? = null

    /**
     * Configures the SDK for all later payments. Call it before the first payment, for example in your Application class.
     *
     * @param brandColor **Deprecated.** Use [appearance] with `PayCrossAppearance.brand(color)`.
     *   Ignored when [appearance] is set.
     * @param testCardPrefill Ignored in production.
     * @param googlePayMerchantId Google Business Console merchant ID. Required for PRODUCTION
     *   Google Pay requests; optional in TEST.
     * @param locale BCP 47 tag, e.g. "fr" or "fr-CA", for the sheet's own copy. Null follows the
     *   payment session's locale, then the device. Applies to the sheet only.
     */
    fun init(
        environment: PayCrossEnvironment,
        @ColorInt brandColor: Int? = null,
        testCardPrefill: TestCardPrefill? = null,
        googlePayMerchantId: String? = null,
        appearance: PayCrossAppearance? = null,
        locale: String? = null
    ) {
        // ApiClient caches its base URL, so a changed environment must reset it.
        val environmentChanged = config?.environment != null && config?.environment != environment
        config = PayCrossConfig(
            environment,
            brandColor,
            testCardPrefill,
            googlePayMerchantId,
            appearance,
            locale
        )
        if (environmentChanged) {
            ApiClient.reset()
        }
    }

    internal fun requireConfig(): PayCrossConfig =
        config ?: throw IllegalStateException(
            "PayCross.init() must be called before using the SDK"
        )

    internal fun getConfigOrNull(): PayCrossConfig? = config

    /**
     * Calls listener on the main thread for each payment attempt that fails while the sheet is open, until owner is
     * destroyed. It is not the outcome of the payment: the PayCrossResult and your server's webhook decide. Do not
     * fulfil or cancel an order, or create a new session, from it. The Activity that launched the sheet is behind it,
     * so do not commit fragment transactions or show dialogs here. Register in onCreate, next to
     * registerForActivityResult. An attempt that fails while the owner is destroyed is not delivered later. After a
     * process death the launching Activity is recreated only when the sheet closes; to keep hearing attempts, register
     * in Application.onCreate with ProcessLifecycleOwner.get() (androidx.lifecycle:lifecycle-process) and capture no
     * Activity.
     */
    @MainThread
    fun addFailedAttemptListener(owner: LifecycleOwner, listener: PayCrossFailedAttemptListener) {
        FailedAttemptListeners.add(owner, listener)
    }

    @MainThread
    fun removeFailedAttemptListener(listener: PayCrossFailedAttemptListener) {
        FailedAttemptListeners.remove(listener)
    }

    @VisibleForTesting
    internal fun reset() {
        config = null
        ApiClient.reset()
        FailedAttemptListeners.clear()
    }
}

/**
 * Marks the registration of a wrapper SDK, such as the PayCross Flutter plugin. Merchant apps must not use it.
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "Reserved for PayCross wrapper SDKs. Merchant apps must not call it.")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class PayCrossWrapperApi

/**
 * Names the wrapper SDK that hosts this SDK, so PayCross can tell its traffic apart. Only wrapper SDKs call it.
 * Call it once at start-up, before or after [PayCross.init]. The last valid call wins.
 *
 * @param name A letter, then up to 23 letters or digits, for example "Flutter".
 * @param version Up to 32 letters, digits, dots, plus signs or hyphens, starting with a letter or digit, for example "0.9.0". An invalid name or version is ignored: nothing is thrown and the previous registration stays.
 */
@PayCrossWrapperApi
@JvmSynthetic
fun PayCross.registerWrapper(name: String, version: String) {
    ClientIdentity.register(name, version)
}
