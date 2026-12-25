package com.uberanalyzer.service

/** Main-thread owned gate. One active capture and only the newest pending request. */
internal class CaptureCycle {
    data class Token(val generation: Long, val startedAt: Long, val requestedAt: Long)
    private var generation = 0L
    private var active: Token? = null
    private var pendingAt: Long? = null

    fun begin(now: Long, requestedAt: Long = now): Token? {
        if (active != null) {
            requestAnother(requestedAt)
            return null
        }
        return Token(++generation, now, requestedAt).also { active = it; pendingAt = null }
    }

    fun requestAnother(requestedAt: Long) {
        pendingAt = maxOf(pendingAt ?: requestedAt, requestedAt)
    }

    fun isCurrent(token: Token): Boolean = active == token

    fun finish(token: Token): Long? {
        if (!isCurrent(token)) return null
        active = null
        return pendingAt.also { pendingAt = null }
    }

    fun invalidate() {
        active = null
        pendingAt = null
    }
}
