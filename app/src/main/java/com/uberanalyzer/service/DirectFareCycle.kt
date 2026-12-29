package com.uberanalyzer.service

/** Main-thread gate: a quick fare gesture never replaces the next full projection.
 * A device whose accessibility tree exposes no badges is not probed on every OCR scan. */
internal class DirectFareCycle {
    private var needsProjection = false
    private var missingNodeReads = 0
    private var retryNodesAt = 0L

    fun mayAttemptDirect(): Boolean = !needsProjection
    fun requireProjection() { needsProjection = true }
    fun onProjection(confirmed: Boolean) {
        if (confirmed) needsProjection = false
    }

    fun mayReadNodes(now: Long): Boolean = mayAttemptDirect() && now >= retryNodesAt

    fun onNodeRead(now: Long, hasBadge: Boolean) {
        if (hasBadge) {
            missingNodeReads = 0
            retryNodesAt = 0L
        } else if (++missingNodeReads >= 2) {
            retryNodesAt = now + 3000L
            missingNodeReads = 0
        }
    }
}
