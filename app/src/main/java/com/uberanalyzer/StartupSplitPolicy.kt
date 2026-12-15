package com.uberanalyzer

internal object StartupSplitPolicy {
    fun fromLauncher(launcherIntent: Boolean, restoring: Boolean) = launcherIntent && !restoring

    fun shouldSplit(enabled: Boolean, focused: Boolean, alreadySplit: Boolean) =
        enabled && focused && !alreadySplit
}
