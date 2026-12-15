package com.paycross.sdk.internal.ui

import androidx.test.platform.app.InstrumentationRegistry

// WHY: sendKeyDownUpSync does not reach the window's back dispatcher; the shell key event is what the system sends.
internal fun pressSystemBack() {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    Thread { automation.executeShellCommand("input keyevent 4").close() }.apply {
        start()
        join()
    }
}
