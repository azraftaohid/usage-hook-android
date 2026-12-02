package me.azraftaohid.usagehook.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageHookAppShellTest {

    @Test
    fun `back on Home tab returns null so system exits app`() {
        assertNull(backDestinationForTab(AppTab.HOME))
    }

    @Test
    fun `back on any secondary tab navigates to Home`() {
        val secondaryTabs = AppTab.entries.filter { it != AppTab.HOME }
        secondaryTabs.forEach { tab ->
            assertEquals(AppTab.HOME, backDestinationForTab(tab))
        }
    }

    @Test
    fun `two consecutive backs from secondary tab return to Home then exit`() {
        val firstBack = backDestinationForTab(AppTab.LOGS)
        assertEquals(AppTab.HOME, firstBack)
        assertNull(backDestinationForTab(firstBack!!))
    }
}
