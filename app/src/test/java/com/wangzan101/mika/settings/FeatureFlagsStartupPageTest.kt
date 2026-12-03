package com.wangzan101.mika.settings

import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest.MemoryPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureFlagsStartupPageTest {
    @Test fun defaultsToWorkspaceAndPersistsEitherChoice() {
        val prefs = MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertEquals(ShikeStartupPage.TestWorkspace, flags.shikeStartupPage())

        flags.setShikeStartupPage(ShikeStartupPage.Chat)
        assertEquals(ShikeStartupPage.Chat, FeatureFlags(prefs).shikeStartupPage())

        flags.setShikeStartupPage(ShikeStartupPage.TestWorkspace)
        assertEquals(ShikeStartupPage.TestWorkspace, FeatureFlags(prefs).shikeStartupPage())
    }

    @Test fun unknownStoredValueFallsBackToWorkspace() {
        val prefs = MemoryPrefs()
        prefs.edit().putString("shike_startup_page", "unknown").apply()
        assertEquals(ShikeStartupPage.TestWorkspace, FeatureFlags(prefs).shikeStartupPage())
    }
}
