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
        assertTrue(StartupSplitPolicy.shouldRun(true, true))
        assertFalse(StartupSplitPolicy.shouldRun(false, true))
        assertFalse(StartupSplitPolicy.shouldRun(true, false))
    }
}
