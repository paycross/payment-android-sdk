package com.paycross.sdk.internal.util

internal object DeviceInfo {
    private const val MAX_LENGTH = 64
    private const val TABLET_MIN_WIDTH_DP = 600
    private const val UNKNOWN = "unknown"

    // WHY: an undefined smallest width reads as 0 or Int.MAX_VALUE, and neither says anything about the device.
    fun type(smallestScreenWidthDp: Int): String? = when {
        smallestScreenWidthDp <= 0 || smallestScreenWidthDp == Int.MAX_VALUE -> null
        smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP -> "tablet"
        else -> "phone"
    }

    fun os(release: String?): String? = clean(release)?.let { cut("Android $it") }

    fun model(manufacturer: String?, model: String?): String? {
        val name = clean(model) ?: return null
        val maker = clean(manufacturer)
        return cut(if (maker == null) name else "$maker $name")
    }

    private fun clean(value: String?): String? {
        if (value == null) return null
        val text = buildString(value.length) {
            for (c in value) append(if (c.isISOControl()) ' ' else c)
        }.trim()
        return text.takeUnless { it.isEmpty() || it.equals(UNKNOWN, ignoreCase = true) }
    }

    private fun cut(text: String): String {
        if (text.length <= MAX_LENGTH) return text
        val end = if (text[MAX_LENGTH - 1].isHighSurrogate()) MAX_LENGTH - 1 else MAX_LENGTH
        return text.substring(0, end).trimEnd()
    }
}
