package com.uberanalyzer.service

/** In-memory only. Local expiration is keyed to a stable offer and selected destination. */
internal class DirectionAlternativeTimer {
    private data class Shown(val atMs: Long, var lastObservedMs: Long = atMs, var expired: Boolean = false)
    private var scope: String? = null
    private var active: String? = null
    private val shown = mutableMapOf<String, Shown>()

    fun resetIfChanged(destination: String?) {
        if (scope == destination) return
        scope = destination
        active = null
        shown.clear()
    }

    fun visible(key: String?, nowMs: Long): Boolean {
        active = key
        if (key == null) return false
        shown.entries.removeAll { (identity, state) ->
            identity != key && nowMs - state.lastObservedMs >= 60 * 60_000L
        }
        val recorded = shown[key]
        if (recorded != null) {
            recorded.lastObservedMs = nowMs
            return !recorded.expired
        }
        // Do not forget a recent expiry just to make room for another offer.
        if (shown.size >= 512) return false
        shown[key] = Shown(nowMs)
        return true
    }

    fun deadline(key: String, seconds: Int): Long? =
        shown[key]?.takeUnless { it.expired }?.atMs?.plus(seconds.coerceIn(5, 120) * 1_000L)

    fun expire(key: String, nowMs: Long, seconds: Int): Boolean {
        val state = shown[key] ?: return false
        if (active != key || state.expired || nowMs < (deadline(key, seconds) ?: return false)) return false
        state.expired = true
        state.lastObservedMs = nowMs
        return true
    }

    fun isExpired(key: String?) = key != null && shown[key]?.expired == true
}
