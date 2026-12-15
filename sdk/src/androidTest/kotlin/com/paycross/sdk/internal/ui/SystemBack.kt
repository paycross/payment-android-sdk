package com.paycross.sdk.internal.ui

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

internal fun pressSystemBack() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    Thread {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input keyevent 4")).use { it.readBytes() }
    }.apply {
        start()
        join()
    }
}
