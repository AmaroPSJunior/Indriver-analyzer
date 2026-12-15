package com.uberanalyzer

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.uberanalyzer.update.AppRelease
import com.uberanalyzer.update.ForegroundUpdateSession
import com.uberanalyzer.update.ReleaseClient
import com.uberanalyzer.update.ReleasePolicy
import java.util.concurrent.Executors

/** Checks on process foreground entries, not on per-window focus or internal navigation. */
class AnalyzerApplication : Application(), Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val session = ForegroundUpdateSession<AppRelease>()
    private val started = mutableSetOf<Activity>()
    private val resumed = linkedSetOf<Activity>()
    private var offerForUpdater: AppRelease? = null
    private val backgroundCheck = Runnable {
        if (started.isEmpty()) {
            session.leave()
            offerForUpdater = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        started.add(activity)
        handler.removeCallbacks(backgroundCheck)
        val token = session.enter()
        if (activity is AppUpdateActivity) session.suppress()
        if (token != null) {
            worker.execute {
                val candidate = runCatching {
                    val installed = installedCode()
                    val release = ReleaseClient.latest()
                    release.takeIf { ReleasePolicy.validForegroundOffer(it.tag, it.url, it.size, it.digest, installed) }
                }.getOrNull()
                handler.post {
                    session.complete(token, candidate)
                    presentIfReady()
                }
            }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        resumed.add(activity)
        if (activity is AppUpdateActivity) session.suppress()
        else presentIfReady()
    }

    override fun onActivityPaused(activity: Activity) {
        resumed.remove(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        started.remove(activity)
        if (started.isEmpty()) handler.postDelayed(backgroundCheck, BACKGROUND_DEBOUNCE_MS)
    }

    override fun onActivityDestroyed(activity: Activity) {
        resumed.remove(activity)
        started.remove(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity is AppUpdateActivity) session.suppress()
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    internal fun suppressForegroundOffer() { session.suppress() }

    internal fun consumeForegroundOffer(): AppRelease? =
        offerForUpdater.also { offerForUpdater = null }

    private fun presentIfReady() {
        val target = resumed.lastOrNull() ?: return
        if (target.isDestroyed || target.isFinishing || started.none { it === target } ||
            started.any { it is AppUpdateActivity }) return
        val release = session.take() ?: return
        if (!runCatching { ReleasePolicy.isNewer(release.tag, installedCode()) }.getOrDefault(false)) return
        offerForUpdater = release
        if (runCatching { AppUpdateActivity.open(target) }.isFailure) offerForUpdater = null
    }

    @Suppress("DEPRECATION")
    private fun installedCode(): Long {
        val info = packageManager.getPackageInfo(packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }

    private companion object {
        // Activity swaps and configuration recreation can briefly have no started Activity.
        const val BACKGROUND_DEBOUNCE_MS = 700L
    }
}
