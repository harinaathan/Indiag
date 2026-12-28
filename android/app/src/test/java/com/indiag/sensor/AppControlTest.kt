package com.indiag.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppControlTest {
    @Test fun onlyWellFormedPackageNamesAreKept() {
        assertEquals(setOf("com.whatsapp", "org.example.app_1"), AppControl.parse(" com.whatsapp, org.example.app_1 ,bad name,;rm -rf,x"))
        assertEquals(emptySet<String>(), AppControl.parse(null))
    }

    @Test fun aRuleMatchesOnlyTheAppInFront() {
        val pause = AppControl.parse("com.whatsapp,com.google.android.dialer")
        assertEquals("com.whatsapp", AppControl.rule("com.whatsapp", pause))
        assertNull(AppControl.rule("com.google.android.apps.maps", pause))
        assertNull(AppControl.rule(null, pause))
        assertNull(AppControl.rule("screen.off", pause))
    }
}
