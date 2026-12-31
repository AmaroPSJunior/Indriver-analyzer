package com.uberanalyzer

internal object StartupSplitPolicy {
    fun fromLauncher(launcherIntent: Boolean, restoring: Boolean) = launcherIntent && !restoring

    fun shouldRun(enabled: Boolean, focused: Boolean) = enabled && focused
}
