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

    /** Pixel boxes differ between OCR and accessibility even for the same row.
     * An unchanged node sample must not downgrade a definitive projection or
     * repeatedly revoke its gesture proof. Missing fields alone prove no change. */
    fun hasNewVisualEvidence(previous: List<InDriverRide>, current: List<InDriverRide>): Boolean {
        // A short read, by itself, is no evidence of a departed offer.
        if (current.size > previous.size) return true
        return previous.zip(current).any { (before, after) ->
            fun changedAddress(old: String, fresh: String): Boolean =
                fresh.isNotBlank() && RideSelection.normalize(old) != RideSelection.normalize(fresh)
            val oldRate = FareDismissEvidence.knownRate(before)
            val newRate = FareDismissEvidence.knownRate(after)
            before.screenListIndex != after.screenListIndex ||
                kotlin.math.abs(before.price - after.price) >= 0.005 ||
                changedAddress(before.pickupAddress, after.pickupAddress) ||
                changedAddress(before.dropoffAddress, after.dropoffAddress) ||
                newRate != null && (oldRate == null || kotlin.math.abs(newRate - oldRate) >= 0.005)
        }
    }

    fun visualSignature(rides: List<InDriverRide>): List<List<Any?>> = rides.map {
        listOf(it.screenListIndex, RideSelection.normalize(it.pickupAddress),
            RideSelection.normalize(it.dropoffAddress), kotlin.math.round(it.price * 100).toLong(),
            FareDismissEvidence.knownRate(it)?.let { rate -> kotlin.math.round(rate * 100).toLong() })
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

    fun canProject(observedAt: Long): Boolean = observedAt >= invalidatedAt

    fun admit(observedAt: Long): Boolean {
        if (!canProject(observedAt)) return false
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

/** Suppress repeated polls only while their last preview is still the current
 * projection. A later definitive capture ends that interval immediately. */
internal class CapturePreviewDedup {
    private var key: List<List<Any?>>? = null
    private var observedAt = 0L
    fun record(value: List<List<Any?>>, at: Long) { key = value; observedAt = at }
    fun isRecent(value: List<List<Any?>>, now: Long): Boolean =
        key == value && now - observedAt in 0 until 2500L
    fun clear() { key = null }
}

/** Pure presence delta contract: only a non-expired known identity can be
 * renewed; missing/ambiguous proof never extends a deadline. */
internal object VisualPresenceRefresh {
    /** Same JSON contract used by the accessibility broadcast and the replay. */
    fun projectionJson(projection:RideVisualQueue.Snapshot,visible:List<InDriverRide>,observedAt:Long):String {
        val confirmed=projection.confirmed.mapNotNull{RideVisualQueue.key(it)}.toSet()
        val json=com.uberanalyzer.model.InDriverJsonFormatter.toJsonArray(visible)
        visible.forEachIndexed{index,ride->
            val key=RideVisualQueue.key(ride)
            json.getJSONObject(index).put("visual_confirmed",key!=null && key in confirmed)
                .put("visual_expires_at",key?.let{projection.deadlines[it]} ?: observedAt+5000L)
                .put("visual_fresh",key!=null && key in projection.present)
        }
        return json.toString()
    }

    /** Shared receiver's exact identity matching, including same-price offers. */
    fun matchingProof(proofs:List<org.json.JSONObject>,pickup:String,dropoff:String,price:Double):State? {
        val matching=proofs.singleOrNull{item->
            RideSelection.normalize(item.optString("pickup_address"))==RideSelection.normalize(pickup) &&
                RideSelection.normalize(item.optString("dropoff_address"))==RideSelection.normalize(dropoff) &&
                kotlin.math.round(item.optDouble("price_brl",0.0)*100)==kotlin.math.round(price*100)
        } ?: return null
        return State(matching.optLong("visual_expires_at",0L),matching.optBoolean("visual_fresh",false))
    }

    fun analysisPending(confirmed:Boolean,fresh:Boolean):Boolean = !confirmed && !fresh
    fun presenceUncertain(confirmed:Boolean,expiresAt:Long,now:Long):Boolean = confirmed && expiresAt<=now
    data class State(val expiresAt: Long,val fresh: Boolean)
    fun mergeFull(incoming: State, previous: State?, now: Long, preserveNewerPresence: Boolean = false): State =
        if (previous!=null && previous.expiresAt>now &&
            (previous.expiresAt>incoming.expiresAt || preserveNewerPresence && previous.expiresAt==incoming.expiresAt)) previous
        else incoming

    fun merge(previous: State, proposed: State?, now: Long,allowExpiredKnown:Boolean=false): State {
        if (proposed==null || previous.expiresAt<=now && !allowExpiredKnown || proposed.expiresAt<previous.expiresAt) return previous
        // A membership-only proof can renew its last-known display
        // deadline without claiming current price-box or action evidence.
        if (!proposed.fresh) return proposed
        return proposed
    }
}
