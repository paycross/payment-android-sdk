package com.paycross.sdk.internal.ui

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

internal fun pressSystemBack() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    var failure: Throwable? = null
    Thread {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input keyevent 4")).use { it.readBytes() }
        } catch (t: Throwable) {
            failure = t
        }
    }.apply {
        start()
        join()
    }
    failure?.let { throw it }
}
