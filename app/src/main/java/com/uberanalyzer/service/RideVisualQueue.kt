package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import kotlin.math.abs

/**
 * Read-only queue projection. Capture/action evidence remains on recentRides;
 * this ledger is never a source of gesture targets. An omitted row is unknown,
 * not a removal. Only a corroborated original queue or explicit empty state
 * replaces membership; provisional additions have independent lifetimes.
 */
internal class RideVisualQueue<S>(private val ttlMs: Long = 5000L, private val confirmedTtlMs: Long = 8000L) {
    data class Snapshot(val rows: List<InDriverRide>, val confirmed: List<InDriverRide>, val complete: Boolean,
        val deadlines: Map<Key,Long>, val present: Set<Key>)
    private data class Entry(val ride: InDriverRide, val confirmed: Boolean, val seenAt: Long)
    private var entries = emptyList<Entry>()
    private var scope: S? = null
    private var latestAt = 0L
    private var lastMembershipAt = 0L
    private var latestRows = emptyList<InDriverRide>()
    private var replacementCandidate = emptyList<InDriverRide>()
    private var replacementAt = 0L

    data class Key(val pickup: String, val dropoff: String, val cents: Long)

    companion object {
        fun key(ride: InDriverRide): Key? {
            fun address(value: String) = (RideAddressParser.isAddress(value) || RideAddressParser.isArea(value)) &&
                RideSelection.normalize(value).length >= 5
            return if (ride.price.isFinite() && ride.price > 0.0 && ride.price < Long.MAX_VALUE / 100.0 &&
                address(ride.pickupAddress) && address(ride.dropoffAddress))
                Key(RideSelection.normalize(ride.pickupAddress),RideSelection.normalize(ride.dropoffAddress),
                    kotlin.math.round(ride.price*100).toLong()) else null
        }

        fun hasPosition(row: InDriverRide): Boolean {
            val y=row.screenRowY ?: return false
            val top=row.screenPriceTop ?: return false
            val bottom=row.screenPriceBottom ?: return false
            val left=row.screenPriceLeft ?: return false
            val right=row.screenPriceRight ?: return false
            return row.regionIdentityUnique && row.farePositionVerified && bottom>top && right>left && y in top..bottom
        }

        fun samePosition(a: InDriverRide, b: InDriverRide): Boolean {
            if (!hasPosition(a) || !hasPosition(b)) return false
            val height=minOf(a.screenPriceBottom!!-a.screenPriceTop!!, b.screenPriceBottom!!-b.screenPriceTop!!)
            val tolerance=(height/2).coerceIn(4,24)
            return abs(a.screenRowY!!-b.screenRowY!!) <= tolerance &&
                abs(a.screenPriceLeft!!-b.screenPriceLeft!!) <= tolerance
        }

        /** Internal parser completeness alone does not prove the viewport. Use
         * this only to qualify observations before independent corroboration. */
        fun coherent(rows: List<InDriverRide>, requireComplete: Boolean = true): Boolean =
            rows.isNotEmpty() && rows.all { (!requireComplete || it.regionCaptureComplete) && hasPosition(it) && key(it)!=null } &&
                rows.map(::key).distinct().size==rows.size &&
                rows.withIndex().all { (i,r) -> r.screenListIndex==i && r.regionOriginalRowIndex==i } &&
                rows.zipWithNext().all { (a,b) -> a.screenPriceBottom!!<b.screenPriceTop!! }
    }

    fun observe(current: S, rows: List<InDriverRide>, complete: Boolean,
        observedAt: Long, confirmedEmpty: Boolean = false, sourceComplete: Boolean = false): Snapshot {
        if (observedAt<=0) return snapshot(emptySet(),false)
        if (observedAt<latestAt) {
            // A newer independent probe can repeat the same list while OCR
            // finishes. It may corroborate that exact older result, but cannot
            // revive different membership, order, price or geometry.
            if (!complete || observedAt<lastMembershipAt || current!=scope || rows.size!=latestRows.size ||
                rows.zip(latestRows).any { (a,b) -> key(a)!=key(b) || !samePosition(a,b) })
                return snapshot(emptySet(),false)
            return applyObservation(current, latestRows, complete, latestAt, confirmedEmpty, false)
        }
        return applyObservation(current,rows,complete,observedAt,confirmedEmpty,sourceComplete)
    }

    private fun applyObservation(current: S, rows: List<InDriverRide>, complete: Boolean,
        observedAt: Long, confirmedEmpty: Boolean, sourceComplete: Boolean): Snapshot {
        if (current!=scope) {
            scope=current
            entries=emptyList()
            replacementCandidate=emptyList()
        }
        latestAt=observedAt
        latestRows=rows.toList()
        // Unknown presence is displayed as last-known, not indefinitely current.
        // Each row expires from its own last positive proof, never from a timer
        // attached to a different offer or to the preview as a whole.
        val beforeExpiry=entries.size
        entries=entries.filter { entry ->
            val ttl=if (entry.confirmed) confirmedTtlMs else ttlMs
            observedAt-entry.seenAt<ttl || rows.count { row ->
                key(row)==key(entry.ride) && hasPosition(row)
            }==1
        }
        if (entries.size!=beforeExpiry) lastMembershipAt=maxOf(lastMembershipAt,observedAt)
        if (confirmedEmpty && complete && rows.isEmpty()) {
            entries=emptyList()
            replacementCandidate=emptyList()
            lastMembershipAt=observedAt
            return snapshot(emptySet(),true)
        }

        val keys=rows.map(::key)
        val previous=entries.map { key(it.ride) }
        // On devices with no complete accessibility tree, two separated
        // coherent original reads can prove a changed occupant (not just a
        // blank tail). The second read must reproduce the identity and box.
        val occupiedReplacement=rows.withIndex().any { (i,row) ->
            i<entries.size && previous[i]!=keys[i] && previous[i] !in keys &&
                samePosition(entries[i].ride,row)
        }
        val departures=entries.filter { it.confirmed && key(it.ride) !in keys }
        val coversDepartures=departures.all { old -> rows.any { samePosition(old.ride,it) } }
        // Both readers can compact an omitted middle card into a lower index.
        // An unchanged physical box with a different logical index is not a
        // proved reorder, even if both parsers report internal completeness.
        val compressedRank=rows.any { row ->
            entries.any { old -> key(old.ride)==key(row) && samePosition(old.ride,row) &&
                old.ride.regionOriginalRowIndex!=row.regionOriginalRowIndex }
        }
        var repeatedReplacement=false
        var accepted=complete && coherent(rows) && !compressedRank
        if (!accepted && sourceComplete && coherent(rows) && occupiedReplacement && !compressedRank) {
            repeatedReplacement=observedAt>replacementAt && rows.size==replacementCandidate.size &&
                rows.zip(replacementCandidate).all { (a,b) -> key(a)==key(b) && samePosition(a,b) }
            accepted=repeatedReplacement && coversDepartures
            replacementCandidate=rows.toList()
            replacementAt=observedAt
        } else if (keys.filterNotNull().any { it !in replacementCandidate.map(::key) }) {
            replacementCandidate=emptyList()
        }
        // Even two readers can miss the same tail. Require positive physical
        // occupancy for every departed prior row; otherwise it remains unknown
        // until its own bounded last-presence lifetime ends.
        val partialReplacementProof=accepted || repeatedReplacement
        if (accepted && departures.isNotEmpty() && !coversDepartures) accepted=false
        if (accepted) {
            entries=rows.map { Entry(it,true,observedAt) }
            lastMembershipAt=observedAt
            replacementCandidate=emptyList()
            return snapshot(entries.indices.toSet(),true)
        }
        // A fresh row can renew only its uniquely matching identity and box.
        // The prior visible order remains stable while membership is uncertain.
        val next=entries.toMutableList()
        val currentBoxes=mutableSetOf<Int>()
        val currentPresence=mutableSetOf<Int>()
        for ((i,row) in rows.withIndex()) {
            val k=keys[i] ?: continue
            if (keys.count { it==k }!=1 || !hasPosition(row)) continue
            val existing=next.indices.filter { key(next[it].ride)==k }
            if (existing.size==1) {
                val index=existing.single()
                val old=next[index]
                val positionMatches=samePosition(old.ride,row)
                // Presence and price-box placement are independent. A uniquely
                // recognized card that moved renews its identity, not its old box.
                val updated=row.copy(
                    screenListIndex=old.ride.screenListIndex,
                    regionOriginalRowIndex=old.ride.regionOriginalRowIndex,
                    explicitRatePerKm=row.explicitRatePerKm ?: old.ride.explicitRatePerKm,
                    fareDismissRateKnown=row.fareDismissRateKnown || old.ride.fareDismissRateKnown,
                    passengerPhoto=row.passengerPhoto.ifEmpty { old.ride.passengerPhoto },
                    screenRowY=if(positionMatches) row.screenRowY else old.ride.screenRowY,
                    screenPriceLeft=if(positionMatches) row.screenPriceLeft else old.ride.screenPriceLeft,
                    screenPriceTop=if(positionMatches) row.screenPriceTop else old.ride.screenPriceTop,
                    screenPriceRight=if(positionMatches) row.screenPriceRight else old.ride.screenPriceRight,
                    screenPriceBottom=if(positionMatches) row.screenPriceBottom else old.ride.screenPriceBottom)
                next[index]=Entry(updated,old.confirmed,observedAt)
                currentPresence.add(index)
                if (positionMatches) currentBoxes.add(index)
            } else if (existing.isEmpty() && partialReplacementProof && i<next.size &&
                key(next[i].ride) !in keys && samePosition(next[i].ride,row)) {
                // Two coherent reads prove this exact changed occupant, not
                // an unrelated missing tail. Replace only its own slot.
                next[i]=Entry(row,true,observedAt)
                lastMembershipAt=maxOf(lastMembershipAt,observedAt)
                currentBoxes.add(i)
                currentPresence.add(i)
            } else if (existing.isEmpty() && row.screenListIndex==next.size &&
                next.none { samePosition(it.ride,row) }) {
                // A new separately positioned tail can be displayed while the
                // full-list proof is pending, without changing existing colors.
                next.add(Entry(row,false,observedAt))
                currentBoxes.add(next.lastIndex)
                currentPresence.add(next.lastIndex)
            }
        }
        entries=next
        return snapshot(currentBoxes,false,currentPresence)
    }

    /**
     * A single independently current, coherent reader may prove every
     * retained row's presence (e.g. on devices with partial accessibility).
     * It cannot remove or replace membership, and never grants action itself.
     */
    fun confirmCurrent(current: S, rows: List<InDriverRide>, observedAt: Long): Boolean {
        if (current!=scope || observedAt<lastMembershipAt || !coherent(rows) || rows.size!=entries.size ||
            (observedAt<latestAt && (rows.size!=latestRows.size ||
                rows.zip(latestRows).any { (a,b) -> key(a)!=key(b) || !samePosition(a,b) })) ||
            rows.zip(entries).any { (row,e) -> key(row)!=key(e.ride) || !samePosition(row,e.ride) ||
                row.regionOriginalRowIndex!=e.ride.regionOriginalRowIndex }) return false
        entries=entries.map { it.copy(confirmed=true) }
        return true
    }

    fun confirmedSnapshot(): Snapshot = snapshot(entries.indices.toSet(),false)

    private fun snapshot(currentBoxes: Set<Int>, complete: Boolean, currentPresence: Set<Int> = currentBoxes): Snapshot {
        val visible=entries.mapIndexed { index,e ->
            val row=e.ride.copy(screenListIndex=index,regionOriginalRowIndex=index)
            // A compacted last-known queue after expiry does not prove a new
            // physical rank. Require the established original slot as well.
            if (index in currentBoxes && (complete || e.ride.regionOriginalRowIndex==index)) row else row.copy(screenRowY=null, screenPriceLeft=null,
                screenPriceRight=null,screenPriceTop=null,screenPriceBottom=null,farePositionVerified=false,
                regionCaptureComplete=false,selectionPriceLabelVerified=false)
        }
        val deadlines = entries.mapNotNull { e ->
            key(e.ride)?.let { it to e.seenAt + (if (e.confirmed) confirmedTtlMs else ttlMs) }
        }.toMap()
        val present=visible.filterIndexed { i,_ -> i in currentPresence }.mapNotNull(::key).toSet()
        return Snapshot(visible,visible.filterIndexed { i,_ -> entries[i].confirmed },complete,deadlines,present)
    }
}
