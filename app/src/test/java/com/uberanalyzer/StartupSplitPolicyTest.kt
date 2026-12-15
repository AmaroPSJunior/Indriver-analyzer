package com.uberanalyzer

import org.junit.Assert.*
import org.junit.Test

class StartupSplitPolicyTest {
    @Test fun onlyFreshLauncherIntentsCanQueueAutomaticSplit() {
        assertTrue(StartupSplitPolicy.fromLauncher(true, false))
        assertFalse(StartupSplitPolicy.fromLauncher(true, true))
        assertFalse(StartupSplitPolicy.fromLauncher(false, false))
    }

    @Test fun automaticSplitWaitsForVisibleWindowAndRespectsPreference() {
        assertTrue(StartupSplitPolicy.shouldSplit(true, true, false))
        assertFalse(StartupSplitPolicy.shouldSplit(false, true, false))
        assertFalse(StartupSplitPolicy.shouldSplit(true, false, false))
        assertFalse(StartupSplitPolicy.shouldSplit(true, true, true))
    }
}
