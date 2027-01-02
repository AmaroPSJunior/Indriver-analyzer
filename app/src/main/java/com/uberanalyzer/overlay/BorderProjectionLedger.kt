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
    private var rankProofAt=0L
    private var rankProjectionAt=0L
    private var ranks: List<Identity?>?=null
    private var originalSlots: Map<Identity,Int> = emptyMap()

    fun snapshot() = Snapshot(scope, markers.toList())

    fun replace(current: Scope, rows: List<Evidence>, observedAt: Long, now: Long): Snapshot {
        if (!fresh(observedAt, now)) return expire(now)
        if (scope!=current) {
            ranks=null
            originalSlots=emptyMap()
            rankProofAt=0L
            rankProjectionAt=0L
        }
        scope = current
        latestObservationAt = observedAt
        markers = rows.mapNotNull { row ->
            val slot = row.slot ?: return@mapNotNull null
            if (slot < 0 || !row.box.valid() || !row.box.intersects(current.bounds)) null
            else Marker(row, slot, observedAt + ttlMs).takeIf { matchesRank(it,observedAt) }
        }
        originalSlots=markers.mapNotNull { marker ->
            marker.evidence.identity?.let { id->marker.evidence.originalRow?.let { row->id to row } }
        }.toMap()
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
            ranks=null
            originalSlots=emptyMap()
            rankProofAt=0L
            rankProjectionAt=0L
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
            else Marker(evidence.copy(slot = old.slot), old.slot, observedAt + ttlMs).takeIf { matchesRank(it,observedAt) }
        }
        // During an async filter, a departed preceding accepted slot can
        // change the colors of later survivors. Without the new map projection
        // we preserve only its contiguous unchanged prefix, never stale color.
        markers = if (rows.all { it.slot == null })
            retained.sortedBy { it.slot }.takeWhileIndexed { index, marker -> marker.slot == index }
        else retained
        return expire(now)
    }

    /** Merge only actual independently positioned rows. An omission is not
     * a new position proof: keep an already proved same-rank box only within
     * its own lifetime and the current position-invalidation boundary. A
     * mentioned but unproved/moved identity explicitly loses its old box. */
    fun mergePartial(current: Scope, rows: List<Evidence>, expected: List<Identity?>?,
        mentioned: List<Identity>, observedAt: Long, invalidatedAt: Long, now: Long,
        observedBoxes: List<Evidence> = rows, graceDeadlineAt: Long = 0L): Snapshot {
        if (!fresh(observedAt, now) || observedAt<invalidatedAt) return expire(now)
        if (scope!=current) {
            markers=emptyList()
            ranks=null
            originalSlots=emptyMap()
            rankProofAt=0L
            rankProjectionAt=0L
        }
        scope=current
        latestObservationAt=observedAt
        val prior=markers
        val priorUnique=prior.groupBy{it.evidence.identity}
        val observations=rows.filter{it.identity!=null}.groupBy{it.identity}
        val mentionedCounts=mentioned.groupingBy{it}.eachCount()
        // For direction/region the currently displayed map owns rank;
        // a raw partial reading cannot assign a new filtered slot.
        val mapRanks=expected ?: ranks
        fun provenRank(identity: Identity, slot:Int):Boolean =
            if(mapRanks!=null) mapRanks.count{it==identity}==1 && mapRanks.getOrNull(slot)==identity
            else priorUnique[identity]?.singleOrNull()?.slot==slot
        val next=linkedMapOf<Int,Marker>()
        prior.forEach { old ->
            val identity=old.evidence.identity ?: return@forEach
            // A fixed, bounded recheck window is not a fresh proof.
            // Retain only a previously positively positioned, uncontradicted
            // marker until that window ends, with its original expiry.
            val positionStillProved=old.expiresAt-ttlMs>=invalidatedAt
            val awaitingFixedRecheck=graceDeadlineAt>now && invalidatedAt<graceDeadlineAt
            if (old.expiresAt>now && (positionStillProved || awaitingFixedRecheck) &&
                priorUnique[identity]?.size==1 && identity !in mentionedCounts &&
                mentioned.none { it.pickup==identity.pickup && it.dropoff==identity.dropoff && it.cents!=identity.cents } &&
                observedBoxes.none { it.identity!=identity && it.box.intersects(old.evidence.box) } &&
                provenRank(identity,old.slot)) next[old.slot]=old
        }
        observations.forEach { (id, candidates)->
            val identity=id ?: return@forEach
            val row=candidates.singleOrNull() ?: return@forEach
            if (mentionedCounts[identity]!=1 || !row.box.valid() || !row.box.intersects(current.bounds)) return@forEach
            val previous=priorUnique[identity]?.singleOrNull()
            val mapSlot=mapRanks?.indexOf(identity)?.takeIf{it>=0}
            val slot=row.slot ?: mapSlot ?: previous?.slot ?: return@forEach
            // The filtered rank is a map decision. The original row proof is
            // retained separately from a marker, never its stale geometry.
            if (row.slot==null && (row.originalRow==null || row.originalRow!=originalSlots[identity])) return@forEach
            if (!provenRank(identity,slot)) return@forEach
            next[slot]=Marker(row.copy(slot=slot),slot,observedAt+ttlMs)
        }
        // A current contradictory price box cannot overlap a retained one.
        val conflicts=next.values.filter { marker ->
            next.values.any{other->other!==marker && other.evidence.box.intersects(marker.evidence.box)}
        }.toSet()
        markers=next.values.filter{it !in conflicts}.sortedBy{it.slot}
        originalSlots=(originalSlots+markers.mapNotNull{ marker ->
            marker.evidence.identity?.let{id->marker.evidence.originalRow?.let{row->id to row}}
        }).filterKeys{ id->mapRanks?.contains(id) ?: true }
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

    private fun matchesRank(marker: Marker, observedAt: Long): Boolean {
        val expected=ranks ?: return true
        if (observedAt>rankProofAt) return true
        val id=marker.evidence.identity ?: return false
        return expected.count { it==id }==1 && expected.getOrNull(marker.slot)==id
    }

    /** UI may publish an independent fare/direction/region decision before
     * the next original reading. Keep prior or newly correct geometry only if
     * its actual painted slot agrees with the visible map. */
    fun reconcileRanks(expected: List<Identity?>, projectionAt: Long, now: Long): Snapshot {
        if (projectionAt<rankProjectionAt) return expire(now)
        rankProjectionAt=projectionAt
        rankProofAt=maxOf(projectionAt,latestObservationAt)
        ranks=expected.toList()
        originalSlots=originalSlots.filterKeys{it in expected}
        markers=markers.filter { marker ->
            val id=marker.evidence.identity
            id!=null && expected.count { it==id }==1 && expected.getOrNull(marker.slot)==id
        }
        return expire(now)
    }

    fun invalidateBefore(requiredAt: Long, now: Long): Snapshot {
        markers = markers.filter { it.expiresAt-ttlMs >= requiredAt }
        latestObservationAt=maxOf(latestObservationAt,requiredAt)
        return expire(now)
    }

    fun clear(at: Long): Snapshot {
        scope = null
        ranks=null
        originalSlots=emptyMap()
        rankProofAt=0L
        rankProjectionAt=0L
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
        const val GRACE_MS=500L
        fun hasReportedMovement(dx: Int, dy: Int): Boolean =
            kotlin.math.abs(dy.toLong())>=4L && dy != Int.MIN_VALUE && dy != Int.MAX_VALUE &&
                (dx == -1 || dx == Int.MIN_VALUE || dx == Int.MAX_VALUE ||
                    kotlin.math.abs(dy.toLong())>=kotlin.math.abs(dx.toLong()))
    }
    private var requiredAt = 0L
    private var fixedDeadlineAt=0L
    private var provenAt = 0L
    fun request(at: Long): Boolean {
        val schedule = requiredAt == 0L
        if(schedule) fixedDeadlineAt=at+GRACE_MS
        requiredAt = maxOf(requiredAt, at)
        return schedule
    }
    fun proof(at: Long) { provenAt = maxOf(provenAt, at) }
    fun pending(): Boolean = requiredAt > 0L
    fun graceDeadlineAt():Long = if(requiredAt>0L) fixedDeadlineAt else 0L
    fun takeRequiredAt(): Long {
        val at=requiredAt
        requiredAt=0L
        fixedDeadlineAt=0L
        return at
    }
    /** The first deadline is fixed. One bounded current read may prove rows
     * after the latest event, before invalidating anything still unproved. */
    fun finishWithRevalidation(revalidate: (Long)->Unit): Long {
        val required=takeRequiredAt()
        if(required>0L) runCatching { revalidate(required) }
        return required
    }

    fun shouldClear(): Boolean {
        val at = requiredAt
        requiredAt = 0L
        fixedDeadlineAt=0L
        return at > provenAt
    }
    fun cancel() { requiredAt = 0L; fixedDeadlineAt=0L }
}
