package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide

/** Early text projection is read-only. It never establishes empty-list, dismissal or
 * selection evidence, and retains original verified card order before enrichment. */
internal object CapturePreviewPolicy {
    fun <T> publishBeforeEnrichment(rows: List<T>, onReady: ((List<T>) -> Unit)?, enrich: (T) -> T): List<T> {
        onReady?.invoke(rows.toList())
        return rows.map(enrich)
    }

    fun canPublish(captureAt: Long, now: Long, invalidatedAt: Long,
        captureEpoch: Long, currentEpoch: Long, currentCapture: Boolean,
        sameWindow: Boolean, gesturePending: Boolean, selectionPending: Boolean): Boolean =
        currentCapture && sameWindow && !gesturePending && !selectionPending &&
            captureEpoch == currentEpoch && RideSelection.isFresh(captureAt, now, invalidatedAt)

    fun hasStableRows(rides: List<InDriverRide>, visible: List<InDriverRide>,
        limit: Int, requireComplete: Boolean): Boolean {
        // A clipped trailing fourth card must not hold back the three fully
        // identified visible rows. A gap within the visible prefix is unsafe.
        val prefix = rides.withIndex().takeWhile { (index, row) ->
            row.screenListIndex == index && row.regionOriginalRowIndex == index &&
                row.regionIdentityUnique && row.farePositionVerified && row.screenRowY != null &&
                row.price.isFinite() && row.price > 0.0 &&
                (index == 0 || rides[index - 1].screenRowY?.let { it < row.screenRowY } == true)
        }.map { it.value }
        val complete = prefix.size == rides.size && rides.all { it.regionCaptureComplete }
        return visible.isNotEmpty() && visible.all { row -> prefix.any { it === row } } &&
            (complete || !requireComplete && visible.size >= limit) &&
            visible.any(RideCaptureRecovery::hasBothAddresses)
    }

    /** Exactly the same fare-badge policy as the definitive projection. Estimated
     * or missing rates cannot exclude a ride. Preserve all other filters. */
    fun valueEligible(rides: List<InDriverRide>, enabled: Boolean, minimum: Double,
        protect: Boolean, protectRate: Double): List<InDriverRide> {
        val fareLimit = if (FareDismissEvidence.verifiedRows(rides).any { it.screenListIndex == 3 && it.fareDismissRateKnown }) 4 else 3
        val values = (0 until fareLimit).map { position ->
            val ride = rides.singleOrNull { it.screenListIndex == position }
            ride?.let(FareDismissEvidence::knownRate) ?: Double.POSITIVE_INFINITY
        }.map { rate ->
            if (protect && rate.isFinite() && rate > 0.0 && !AutoHidePolicy.isBelowThreshold(rate, protectRate))
                Double.POSITIVE_INFINITY else rate
        }
        val rejected = if (enabled) AutoHidePolicy.rejectedPositions(values, minimum, rides.size, fareLimit) else emptyList()
        return rides.filter { ride -> ride.screenListIndex?.let { it !in rejected } != false }
    }
}

/** Native Activity visibility avoids depending on Analyzer's accessibility
 * root being reported on every Android split-screen implementation. */
internal object CapturePreviewWatch {
    @Volatile private var owner: Any? = null
    val visible: Boolean get() = owner != null
    fun set(currentOwner: Any, enabled: Boolean) {
        if (enabled) owner = currentOwner
        else if (owner === currentOwner) owner = null
    }
}

/** A newer visual observation invalidates older gesture evidence even inside
 * RideSelection's ordinary freshness tolerance. Only fresh independently admitted
 * action proof—not a preview—can re-enable actions. */
internal class PreviewActionGate {
    @Volatile private var blocked = false
    @Volatile private var invalidatedAt = 0L

    fun invalidate(observedAt: Long) {
        blocked = true
        invalidatedAt = maxOf(invalidatedAt, observedAt)
    }

    fun admit(observedAt: Long): Boolean {
        if (observedAt < invalidatedAt) return false
        blocked = false
        return true
    }

    fun canUseProof(observedAt: Long): Boolean = !blocked && observedAt >= invalidatedAt
}

/** A removal-only delta can advance the capture clock, but it does not extend
 * or cancel the preview's independent display deadline. */
internal class CapturePreviewExpiry {
    private var token = 0L
    fun begin(): Long = ++token
    fun canExpire(expected: Long, previewActive: Boolean): Boolean = previewActive && expected == token
}
