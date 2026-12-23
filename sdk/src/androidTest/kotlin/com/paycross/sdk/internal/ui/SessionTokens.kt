package com.paycross.sdk.internal.ui

import android.util.Base64
import java.util.UUID

// WHY: PaymentLedger.process outlives a test, so a reused session id carries one test's payment doubt into the next.
internal fun freshSessionToken(): String {
    val claims = """{"sub":"session-${UUID.randomUUID()}","merchant":"merchant-456","amount":9999,"currency":"EUR","exp":4102444800}"""
    val payload = Base64.encodeToString(claims.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    return "eyJhbGciOiJSUzI1NiJ9.$payload.sig"
}
