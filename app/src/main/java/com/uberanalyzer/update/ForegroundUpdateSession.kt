package com.uberanalyzer.update

/** Main-thread only. A stale lookup cannot cross a true foreground boundary. */
internal class ForegroundUpdateSession<T> {
    private var nextToken = 0L
    private var activeToken: Long? = null
    private var blocked = false
    private var candidate: T? = null

    fun enter(): Long? {
        if (activeToken != null) return null
        blocked = false
        candidate = null
        return (++nextToken).also { activeToken = it }
    }

    fun leave() {
        activeToken = null
        blocked = false
        candidate = null
    }

    fun suppress() {
        blocked = true
        candidate = null
    }

    fun complete(token: Long, release: T?) {
        if (activeToken == token && !blocked) candidate = release
    }

    fun take(): T? {
        if (activeToken == null || blocked) return null
        return candidate?.also { suppress() }
    }
}
