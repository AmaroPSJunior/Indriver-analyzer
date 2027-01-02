package com.uberanalyzer.overlay

/** Read-only original-list highlights. Independent lifetime and identity for each
 * price border; no gesture authority, no persisted data and no Android dependencies. */
internal class BorderProjectionLedger(private val ttlMs: Long = 4500L) {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun valid() = right > left && bottom > top
        fun intersects(other: Box) = left < other.right && right > other.left &&
            top < other.bottom && bottom > other.top
    }
    data class Identity(val pickup: String, val dropoff: String, val cents: Long)
    data class Scope(val windowId: Int, val bounds: Box, val filterKey: String)
    data class Evidence(val identity: Identity?, val originalRow: Int?, val slot: Int?, val box: Box)
    data class Marker(val evidence: Evidence, val slot: Int, val expiresAt: Long)
    data class Snapshot(val scope: Scope?, val markers: List<Marker>)

    private var scope: Scope? = null
    private var latestObservationAt = 0L
    private var markers: List<Marker> = emptyList()

    fun snapshot() = Snapshot(scope, markers.toList())

    fun replace(current: Scope, rows: List<Evidence>, observedAt: Long, now: Long): Snapshot {
        if (!fresh(observedAt, now)) return expire(now)
        scope = current
        latestObservationAt = observedAt
        markers = rows.mapNotNull { row ->
            val slot = row.slot ?: return@mapNotNull null
            if (slot < 0 || !row.box.valid() || !row.box.intersects(current.bounds)) null
            else Marker(row, slot, observedAt + ttlMs)
        }
        return expire(now)
    }

    /** A fresh partial prefix can retain ONLY existing, uniquely matching markers
     * at the currently proven slot. It never invents an unconfirmed offer or
     * changes map color without the definitive projection. With async filters,
     * the slot is unknown and the original row must still be the same. */
    fun retain(current: Scope, rows: List<Evidence>?, observedAt: Long, now: Long): Snapshot {
        if (!fresh(observedAt, now)) return expire(now)
        if (scope != current) {
            latestObservationAt = observedAt
            scope = current
            markers = emptyList()
            return snapshot()
        }
        // A current observation without positive box evidence cannot
        // authorize painting stale geometry. No map membership is changed.
        if (rows == null) {
            latestObservationAt = observedAt
            markers=emptyList()
            return snapshot()
        }
        latestObservationAt = observedAt
        val unique = rows.filter { it.identity != null }.groupBy { it.identity }
        val priorCounts = markers.groupingBy { it.evidence.identity }.eachCount()
        val retained = markers.mapNotNull { old ->
            val id = old.evidence.identity ?: return@mapNotNull null
            if (priorCounts[id] != 1) return@mapNotNull null
            val evidence = unique[id]?.singleOrNull() ?: return@mapNotNull null
            if (!evidence.box.valid() || !evidence.box.intersects(current.bounds)) return@mapNotNull null
            val sameRank = if (evidence.slot != null) evidence.slot == old.slot
                else evidence.originalRow != null && evidence.originalRow == old.evidence.originalRow
            if (!sameRank) null
            else Marker(evidence.copy(slot = old.slot), old.slot, observedAt + ttlMs)
        }
        // During an async filter, a departed preceding accepted slot can
        // change the colors of later survivors. Without the new map projection
        // we preserve only its contiguous unchanged prefix, never stale color.
        markers = if (rows.all { it.slot == null })
            retained.sortedBy { it.slot }.takeWhileIndexed { index, marker -> marker.slot == index }
        else retained
        return expire(now)
    }

    private inline fun <T> List<T>.takeWhileIndexed(predicate: (Int,T) -> Boolean): List<T> {
        val count = withIndex().takeWhile { predicate(it.index,it.value) }.size
        return take(count)
    }

    fun expire(now: Long): Snapshot {
        markers = markers.filter { now < it.expiresAt }
        return snapshot()
    }

    fun invalidateChangedRanks(affected: Set<Identity>, now: Long): Snapshot {
        markers=markers.filter { it.evidence.identity !in affected }
        latestObservationAt=maxOf(latestObservationAt,now)
        return expire(now)
    }

    fun invalidateBefore(requiredAt: Long, now: Long): Snapshot {
        markers = markers.filter { it.expiresAt-ttlMs >= requiredAt }
        latestObservationAt=maxOf(latestObservationAt,requiredAt)
        return expire(now)
    }

    fun clear(at: Long): Snapshot {
        scope = null
        markers = emptyList()
        latestObservationAt = maxOf(latestObservationAt, at)
        return snapshot()
    }

    private fun fresh(observedAt: Long, now: Long) =
        observedAt > 0L && observedAt >= latestObservationAt && now >= observedAt && now - observedAt < ttlMs
}

/** An inDrive deletion may emit a scroll event without moving the surviving
 * rows. Revalidate positions promptly; only a real movement or an unproved
 * position beyond the bounded check window must detach the old highlights. */
internal class OverlayPositionRecheck {
    companion object {
        // AccessibilityRecord initializes unspecified deltas to UNDEFINED (-1).
        // A one-pixel negative motion is indistinguishable, so recheck it.
        fun hasReportedMovement(dx: Int, dy: Int): Boolean =
            dy != 0 && dy != -1 && dy != Int.MIN_VALUE && dy != Int.MAX_VALUE
    }
    private var requiredAt = 0L
    private var provenAt = 0L
    fun request(at: Long): Boolean {
        val schedule = requiredAt == 0L
        requiredAt = maxOf(requiredAt, at)
        return schedule
    }
    fun proof(at: Long) { provenAt = maxOf(provenAt, at) }
    fun pending(): Boolean = requiredAt > 0L
    fun takeRequiredAt(): Long {
        val at=requiredAt
        requiredAt=0L
        return at
    }
    fun shouldClear(): Boolean {
        val at = requiredAt
        requiredAt = 0L
        return at > provenAt
    }
    fun cancel() { requiredAt = 0L }
}
