package com.paycross.sdk

data class PayCrossFailedAttempt(
    val transactionId: String?,
    val recovery: Recovery,
    val recoveryRaw: String? = null
)

fun interface PayCrossFailedAttemptListener {
    fun onFailedAttempt(attempt: PayCrossFailedAttempt)
}
