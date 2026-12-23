package com.paycross.sdk.internal.ui

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThreeDsAppLinkTest {

    private val ownPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    @Test
    fun intentLinksCannotReachPrivateComponents() {
        val link = appLink(
            "intent://x#Intent;scheme=bankid;action=android.intent.action.DELETE;" +
                "component=com.other/.Private;launchFlags=0x1;S.secret=1;" +
                "S.browser_fallback_url=https%3A%2F%2Fa.b%2Fback;" +
                "SEL;component=com.other/.Hidden;end",
            ownPackage
        ) { emptyList() }
        val intent = link.intent!!

        assertNull(intent.component)
        assertNull(intent.selector)
        assertNull(intent.clipData)
        assertNull(intent.extras)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertEquals("https://a.b/back", link.fallbackUrl)

        assertNull(appLink("intent://x#Intent;scheme=bankid;package=$ownPackage;end", ownPackage) { emptyList() }.intent)
        assertNull(appLink("bankid:///", ownPackage) { listOf(ownPackage) }.intent)
        assertNull(appLink("intent://x#Intent;scheme=file;end", ownPackage) { emptyList() }.intent)
    }

    @Test
    fun veryLongAppLinksAreIgnored() {
        assertNull(appLink("bankid:///" + "a".repeat(70_000), ownPackage) { emptyList() }.intent)
    }
}
