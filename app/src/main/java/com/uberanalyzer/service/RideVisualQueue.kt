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
        val deadlines: Map<Key,Long>, val present: Set<Key>) {
        /** Only for visual analysis. Does not renew proof or authorize actions. */
        fun readOnlyRows(now:Long):List<InDriverRide> {
            val confirmedKeys=confirmed.mapNotNull(::key).toSet()
            return rows.filter{row->key(row)?.let{it in confirmedKeys || deadlines[it]?.let{at->at>now}==true}==true}
        }
    }
    private data class Entry(val ride: InDriverRide, val confirmed: Boolean, val seenAt: Long,
        val firstProofAt:Long=seenAt)
    private var physicalRebindKeys=emptySet<Key>()
    private var physicalRebindAt=0L
    // Current proved slots and historical candidates are not the same thing.
    // When the new complete prefix is shorter, visible slots stay bounded by
    // the previous viewport. Additional old identities remain historical
    // alternatives (never active rows), and may be restored on fresh proof.
    private var rebindSlotBudget=0
    private var hiddenHistorical=emptyList<Entry>()
    private fun allKnownEntries()=(entries+hiddenHistorical).distinctBy{key(it.ride)}
    private val maxHiddenHistorical=32
    private data class RebindCandidate(val rows:List<InDriverRide>,val at:Long,val captureId:Long,
        val collectionId:String?)
    private var rebindCandidate:RebindCandidate?=null
    /** A modal/window/resize invalidates stored physical proof, not identities.
     * Subsequent original card observations bind each current box individually. */
    fun rebindPhysical(at:Long) {
        physicalRebindAt=at
        rebindSlotBudget=maxOf(rebindSlotBudget,entries.size)
        physicalRebindKeys=allKnownEntries().mapNotNull{key(it.ride)}.toSet()
        rebindCandidate=null
        replacementCandidate=emptyList()
        tailCandidate=emptyList()
        tailRows=emptyList()
    }
    fun suspendedSnapshot():Snapshot=snapshot(emptySet(),false)
    private var entries = emptyList<Entry>()
    private var scope: S? = null
    private var latestAt = 0L
    private var lastMembershipAt = 0L
    private var latestRows = emptyList<InDriverRide>()
    private var replacementCandidate = emptyList<InDriverRide>()
    private var replacementAt = 0L
    private var tailCandidate: List<Key> = emptyList()
    private var tailRows: List<InDriverRide> = emptyList()
    private var tailAt = 0L
    private var tailCaptureId = -1L
    private var tailEvidenceKind = ""

    data class TailCoverage(val top:Int,val bottom:Int,
        val ocr:List<com.uberanalyzer.parser.RideCardLayout.Line>,
        val nodes:List<com.uberanalyzer.parser.RideCardLayout.Line>,
        val captureId:Long, val collection:CollectionEvidence?=null)

    /** Positive native list structure, never inferred from parsed card count.
     * Direct, visible, one-column item children must describe the entire list,
     * with no scroll action and a stable resource ID. No raw addresses stored. */
    data class CollectionEvidence(val resourceId:String,val rowCount:Int,val bounds:Box,
        val items:List<Item>,val hasScrollAction:Boolean) {
        data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int) {
            fun contains(other:Box)=left<=other.left && top<=other.top && right>=other.right && bottom>=other.bottom
            fun valid()=right>left && bottom>top
        }
        data class Item(val rowIndex:Int,val rowSpan:Int,val columnIndex:Int,val columnSpan:Int,val box:Box)
        fun matches(rows:List<InDriverRide>):Boolean = resourceId.isNotBlank() && bounds.valid() &&
            rowCount==rows.size && rowCount>0 && !hasScrollAction && items.size==rowCount &&
            items.map{it.rowIndex}.sorted()==(0 until rowCount).toList() &&
            items.all{item->item.rowSpan==1 && item.columnIndex==0 && item.columnSpan==1 &&
                item.box.valid() && bounds.contains(item.box)} &&
            items.sortedBy{it.rowIndex}.zipWithNext().all{(a,b)->a.box.bottom<=b.box.top} &&
            rows.withIndex().all{(i,row)->
                val item=items.singleOrNull{it.rowIndex==i}
                item!=null && hasPosition(row) && item.box.contains(Box(row.screenPriceLeft!!,
                    row.screenPriceTop!!,row.screenPriceRight!!,row.screenPriceBottom!!))
            }
    }

    fun clear() {
        scope=null
        entries=emptyList()
        physicalRebindKeys=emptySet()
        rebindSlotBudget=0
        hiddenHistorical=emptyList()
        rebindCandidate=null
        latestRows=emptyList()
        replacementCandidate=emptyList()
        tailCandidate=emptyList()
        tailRows=emptyList()
        latestAt=0L
        lastMembershipAt=0L
    }

    /** Parsed omission is insufficient. A comparable complete dual-reader
     * blank span OR positive native collection completion can prove a tail.
     * Native structure is helpful when footer controls occupy the former band
     * or OCR is unavailable, but loading/contradictory card text is never absence. */
    private data class TailWitness(val keys:List<Key>,val kind:String)
    private fun corroboratedTail(rows:List<InDriverRide>,coverage:TailCoverage?,dualComplete:Boolean):TailWitness? {
        if(coverage==null || !coherent(rows) ||
            rows.size>=entries.size || !rows.zip(entries).all{(row,old)->key(row)==key(old.ride) &&
                (key(old.ride) in physicalRebindKeys || samePosition(row,old.ride))}) return null
        val removed=entries.drop(rows.size)
        if(removed.any{e->!e.confirmed || !hasPosition(e.ride) ||
            e.ride.screenCardTop?.let{it>=coverage.top}!=true ||
            e.ride.screenCardBottom?.let{it<=coverage.bottom && it>e.ride.screenPriceBottom!!}!=true}) return null
        val bandTop=removed.first().ride.screenCardTop!!
        val bandBottom=removed.last().ride.screenCardBottom!!
        if(bandTop<=rows.last().screenPriceBottom!! || bandBottom<=bandTop) return null
        val lines=coverage.ocr+coverage.nodes
        val band=lines.filter{it.text.isNotBlank() && it.top<bandBottom && it.bottom>bandTop}
        val loading=Regex("(?i)\\b(carregando|aguarde|buscando\\s+(?:corridas|viagens|solicitações))\\b")
        if(lines.any{loading.containsMatchIn(it.text)}) return null
        val maybeCollection=coverage.collection?.takeIf{it.bounds.top>=coverage.top &&
            it.bounds.bottom<=coverage.bottom && it.matches(rows) && coverage.nodes.isNotEmpty()}
        // A footer is not a card, but any remaining fare/address/action or
        // known passenger in the old tail means the sources conflict.
        val rideResidue=band.any{line->
            val t=line.text.trim()
            com.uberanalyzer.parser.RideParser.extractRidePrices(t).isNotEmpty() ||
                RideAddressParser.isAddress(t) || RideAddressParser.isArea(t) ||
                com.uberanalyzer.parser.RideCardLayout.isCardEnd(t) ||
                removed.any{e->e.ride.passenger.isNotBlank() &&
                    t.equals(e.ride.passenger,ignoreCase=true)}
        }
        val kind=when {
            maybeCollection!=null && !rideResidue -> "collection:"+maybeCollection.resourceId
            dualComplete && removed.none{key(it.ride) in physicalRebindKeys} &&
                coverage.ocr.isNotEmpty() && coverage.nodes.isNotEmpty() && band.isEmpty() -> "dual-blank"
            else -> return null
        }
        return TailWitness(removed.mapNotNull{key(it.ride)},kind)
    }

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

    private fun stableVisualRow(row:InDriverRide,prior:Entry?):InDriverRide {
        if(prior?.confirmed!=true) return row
        val old=prior.ride
        val text=RideSelection.stabilizeVisualText(RideSelection.Identity(row.pickupAddress,row.dropoffAddress,row.price),
            RideSelection.Identity(old.pickupAddress,old.dropoffAddress,old.price))
        return row.copy(pickupAddress=text.pickup,dropoffAddress=text.dropoff)
    }

    fun observe(current: S, rows: List<InDriverRide>, complete: Boolean,
        observedAt: Long, confirmedEmpty: Boolean = false, sourceComplete: Boolean = false,
        observedMembership: Set<Key> = emptySet(), tailCoverage:TailCoverage? = null,
        viewportChanged: Boolean = false,completeCaptureId:Long=observedAt): Snapshot {
        if (observedAt<=0) return snapshot(emptySet(),false)
        if (observedAt<latestAt) {
            // A newer independent probe can repeat the same list while OCR
            // finishes. It may corroborate that exact older result, but cannot
            // revive different membership, order, price or geometry.
            if (!complete || observedAt<lastMembershipAt || current!=scope || rows.size!=latestRows.size ||
                rows.zip(latestRows).any { (a,b) -> key(a)!=key(b) || !samePosition(a,b) })
                return snapshot(emptySet(),false)
            return applyObservation(current, latestRows, complete, latestAt, confirmedEmpty, false, emptySet(),null,false,completeCaptureId)
        }
        return applyObservation(current,rows,complete,observedAt,confirmedEmpty,sourceComplete,observedMembership,tailCoverage,viewportChanged,completeCaptureId)
    }

    private fun applyObservation(current: S, rows: List<InDriverRide>, complete: Boolean,
        observedAt: Long, confirmedEmpty: Boolean, sourceComplete: Boolean, observedMembership: Set<Key>, tailCoverage:TailCoverage?,viewportChanged:Boolean,completeCaptureId:Long): Snapshot {
        if (current!=scope) {
            scope=current
            entries=emptyList()
            physicalRebindKeys=emptySet()
            rebindSlotBudget=0
            hiddenHistorical=emptyList()
            rebindCandidate=null
            replacementCandidate=emptyList()
            tailCandidate=emptyList()
            tailRows=emptyList()
        }
        latestAt=observedAt
        latestRows=rows.toList()
        // A clipped fare during a swipe does not erase a positively observed
        // route. This renews its confirmed membership only, not box or price.
        entries=entries.map{entry->if(entry.confirmed && key(entry.ride) in observedMembership)
            entry.copy(seenAt=observedAt) else entry}
        // A confirmation persists as last-known membership until positive
        // removal/scope evidence. The independent proof deadline still expires
        // for action/health/geometry; only provisional membership ages out.
        val beforeExpiry=entries.size
        entries=entries.filter { entry ->
            entry.confirmed || observedAt-entry.seenAt<ttlMs || rows.count { row ->
                key(row)==key(entry.ride) && hasPosition(row)
            }==1
        }
        if (entries.size!=beforeExpiry) lastMembershipAt=maxOf(lastMembershipAt,observedAt)
        if (confirmedEmpty && complete && rows.isEmpty()) {
            entries=emptyList()
            physicalRebindKeys=emptySet()
            rebindSlotBudget=0
            hiddenHistorical=emptyList()
            rebindCandidate=null
            replacementCandidate=emptyList()
            tailCandidate=emptyList()
            tailRows=emptyList()
            lastMembershipAt=observedAt
            return snapshot(emptySet(),true)
        }

        val keys=rows.map(::key)
        val previous=entries.map { key(it.ride) }
        // After rebind the OLD boxes have no evidentiary value. Two distinct
        // current complete positioned reads can establish new occupied slots
        // without requiring the previous physical coordinates. A shorter read
        // cannot establish an empty tail unless current native collection
        // structure positively covers the entire list.
        val departed=allKnownEntries().filter{it.confirmed && key(it.ride) !in keys}
        val currentEndpoints=rows.flatMap{listOf(RideSelection.normalize(it.pickupAddress),RideSelection.normalize(it.dropoffAddress))}.toSet()
        val departedEndpoints=departed.flatMap{listOf(RideSelection.normalize(it.ride.pickupAddress),
            RideSelection.normalize(it.ride.dropoffAddress))}.toSet()-currentEndpoints
        val coverageLines=tailCoverage?.let{it.ocr+it.nodes}.orEmpty()
        val loading=coverageLines.any{line->val text=RideSelection.normalize(line.text)
            text=="carregando" || text=="aguarde" || text.startsWith("buscando corridas") ||
                text.startsWith("buscando viagens") || text.startsWith("buscando solicitacoes")}
        val departedResidue=coverageLines.any{RideSelection.normalize(it.text) in departedEndpoints}
        val collectionId=tailCoverage?.collection?.takeIf{!loading && !departedResidue && it.matches(rows) &&
            tailCoverage.nodes.isNotEmpty() && it.bounds.top>=tailCoverage.top && it.bounds.bottom<=tailCoverage.bottom}?.resourceId
        val currentComplete=sourceComplete && !loading && coherent(rows) && (complete || collectionId!=null)
        val precedingRebind=rebindCandidate
        val sameRebind=precedingRebind!=null && precedingRebind.rows.size==rows.size &&
            rows.zip(precedingRebind.rows).all{(a,b)->key(a)==key(b) && samePosition(a,b)}
        val twoCurrentRebindProofs=physicalRebindKeys.isNotEmpty() && currentComplete && sameRebind &&
            precedingRebind!!.captureId!=completeCaptureId && observedAt-precedingRebind.at>=350L
        val structuralClosure=twoCurrentRebindProofs && collectionId!=null &&
            precedingRebind?.collectionId==collectionId
        if(physicalRebindKeys.isNotEmpty() && currentComplete) {
            if(!sameRebind || precedingRebind?.collectionId!=collectionId)
                rebindCandidate=RebindCandidate(rows.toList(),observedAt,completeCaptureId,collectionId)
        } else if(precedingRebind!=null && rows.any{row->
                precedingRebind.rows.none{key(it)==key(row) && samePosition(it,row)}}) rebindCandidate=null
        val slotBudget=maxOf(rebindSlotBudget,entries.size)
        val rebindFull=twoCurrentRebindProofs && (rows.size>=slotBudget || structuralClosure)
        val rebindPrefix=twoCurrentRebindProofs && !rebindFull && rows.size<slotBudget
        if(rebindPrefix) {
            // The confirmed current prefix always wins its current order,
            // even when a previous identity moved from a different slot.
            // Prefer old suffix candidates for the visible historical tail,
            // then keep other unmatched confirmed identities out of the
            // active slots rather than duplicate/declare them removed.
            val prior=allKnownEntries()
            val history=(entries.drop(rows.size)+entries.take(rows.size)+hiddenHistorical)
                .filter{it.confirmed && key(it.ride)!=null && key(it.ride) !in keys}
                .distinctBy{key(it.ride)}
            val tailSlots=(slotBudget-rows.size).coerceAtLeast(0)
            val visibleHistory=history.take(tailSlots)
            hiddenHistorical=history.drop(tailSlots).take(maxHiddenHistorical).map{entry->
                // Only the endpoint/price identity is useful for a possible
                // future reappearance. Do not retain passenger media/raw text.
                entry.copy(ride=entry.ride.copy(passengerPhoto="",rawText="",passenger="Passageiro"))
            }
            entries=rows.map{row->Entry(stableVisualRow(row,prior.singleOrNull{key(it.ride)==key(row)}),true,observedAt)}+visibleHistory
            rebindSlotBudget=slotBudget
            physicalRebindAt=observedAt
            physicalRebindKeys=(visibleHistory+hiddenHistorical).mapNotNull{key(it.ride)}.toSet()
            lastMembershipAt=observedAt
            rebindCandidate=null
            replacementCandidate=emptyList()
            tailCandidate=emptyList()
            tailRows=emptyList()
            return snapshot(rows.indices.toSet(),false)
        }

        // On devices with no complete accessibility tree, two separated
        // coherent original reads can prove a changed occupant (not just a
        // blank tail). The second read must reproduce the identity and box.
        val occupiedReplacement=rows.withIndex().any { (i,row) ->
            i<entries.size && previous[i]!=keys[i] && previous[i] !in keys &&
                previous[i] !in physicalRebindKeys && samePosition(entries[i].ride,row)
        }
        val departures=allKnownEntries().filter { it.confirmed && key(it.ride) !in keys }
        val coversDepartures=departures.all { old -> key(old.ride) !in physicalRebindKeys &&
            rows.any { samePosition(old.ride,it) } }
        // Both readers can compact an omitted middle card into a lower index.
        // An unchanged physical box with a different logical index is not a
        // proved reorder, even if both parsers report internal completeness.
        val compressedRank=rows.any { row ->
            entries.any { old -> key(old.ride) !in physicalRebindKeys && key(old.ride)==key(row) && samePosition(old.ride,row) &&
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
        // occupancy for every departed prior row or a corroborated blank
        // physical suffix. Otherwise confirmed membership remains last-known.
        val partialReplacementProof=accepted || repeatedReplacement
        val witness=if(sourceComplete && !compressedRank) corroboratedTail(rows,tailCoverage,complete) else null
        val tail=witness?.keys.orEmpty()
        val tailConfirmed=tail.isNotEmpty() && tail==tailCandidate && witness?.kind==tailEvidenceKind &&
            tailCoverage?.captureId!=tailCaptureId && observedAt-tailAt>=350L && rows.size==tailRows.size && rows.zip(tailRows).all{(a,b)->
                key(a)==key(b) && samePosition(a,b)}
        if(tail.isNotEmpty()){
            if(tail!=tailCandidate || witness?.kind!=tailEvidenceKind || rows.size!=tailRows.size ||
                rows.zip(tailRows).any{(a,b)->key(a)!=key(b)||!samePosition(a,b)}){
                tailCandidate=tail
                tailRows=rows.toList()
                tailAt=observedAt
                tailCaptureId=tailCoverage!!.captureId
                tailEvidenceKind=witness!!.kind
            }
        } else if(rows.any{key(it) in tailCandidate} || observedMembership.any{it in tailCandidate} || sourceComplete && (complete || tailCoverage!=null)){
            tailCandidate=emptyList()
            tailRows=emptyList()
        }
        if(tailConfirmed && witness?.kind?.startsWith("collection:")==true) accepted=true
        if (viewportChanged && complete && coherent(rows) || rebindFull) accepted=true
        if (accepted && departures.isNotEmpty() && !coversDepartures && !tailConfirmed && !viewportChanged && !rebindFull) accepted=false
        if (accepted) {
            val known=allKnownEntries()
            entries=rows.map { row->
                val prior=known.singleOrNull{key(it.ride)==key(row)}
                Entry(stableVisualRow(row,prior),true,observedAt)
            }
            physicalRebindKeys=emptySet()
            rebindSlotBudget=0
            hiddenHistorical=emptyList()
            rebindCandidate=null
            lastMembershipAt=observedAt
            replacementCandidate=emptyList()
            tailCandidate=emptyList()
            tailRows=emptyList()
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
                val rebinding=k in physicalRebindKeys
                val positionMatches=rebinding || samePosition(old.ride,row)
                if(rebinding) physicalRebindKeys=physicalRebindKeys-k
                // Presence and price-box placement are independent. A uniquely
                // recognized card that moved renews its identity, not its old box.
                val updated=stableVisualRow(row,old).copy(
                    screenListIndex=old.ride.screenListIndex,
                    regionOriginalRowIndex=if(rebinding) row.regionOriginalRowIndex else old.ride.regionOriginalRowIndex,
                    explicitRatePerKm=row.explicitRatePerKm ?: old.ride.explicitRatePerKm,
                    fareDismissRateKnown=row.fareDismissRateKnown || old.ride.fareDismissRateKnown,
                    passengerPhoto=row.passengerPhoto.ifEmpty { old.ride.passengerPhoto },
                    screenRowY=if(positionMatches) row.screenRowY else old.ride.screenRowY,
                    screenPriceLeft=if(positionMatches) row.screenPriceLeft else old.ride.screenPriceLeft,
                    screenPriceTop=if(positionMatches) row.screenPriceTop else old.ride.screenPriceTop,
                    screenPriceRight=if(positionMatches) row.screenPriceRight else old.ride.screenPriceRight,
                    screenPriceBottom=if(positionMatches) row.screenPriceBottom else old.ride.screenPriceBottom,
                    screenCardTop=if(rebinding) row.screenCardTop else old.ride.screenCardTop,
                    screenCardBottom=if(rebinding) row.screenCardBottom else old.ride.screenCardBottom)
                // Two separate current reads in the same physical frame may
                // confirm one independently positioned card. This remains a
                // visual fact only; current action authorization is external.
                val first=if(rebinding || !positionMatches) observedAt else old.firstProofAt
                val independentlyConfirmed=positionMatches && observedAt-first>=350L
                next[index]=Entry(updated,old.confirmed || independentlyConfirmed,observedAt,first)
                currentPresence.add(index)
                if (positionMatches) currentBoxes.add(index)
            } else if (existing.isEmpty() && partialReplacementProof && i<next.size &&
                key(next[i].ride) !in keys && key(next[i].ride) !in physicalRebindKeys && samePosition(next[i].ride,row)) {
                // Two coherent reads prove this exact changed occupant, not
                // an unrelated missing tail. Replace only its own slot.
                next[i]=Entry(row,true,observedAt)
                lastMembershipAt=maxOf(lastMembershipAt,observedAt)
                currentBoxes.add(i)
                currentPresence.add(i)
            } else if (existing.isEmpty() && row.screenListIndex==next.size &&
                (rebindSlotBudget==0 || next.size<rebindSlotBudget) && next.none { samePosition(it.ride,row) }) {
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
        if (hiddenHistorical.isNotEmpty() || current!=scope || observedAt<lastMembershipAt || !coherent(rows) || rows.size!=entries.size ||
            (observedAt<latestAt && (rows.size!=latestRows.size ||
                rows.zip(latestRows).any { (a,b) -> key(a)!=key(b) || !samePosition(a,b) })) ||
            rows.zip(entries).any { (row,e) -> key(e.ride) in physicalRebindKeys || key(row)!=key(e.ride) || !samePosition(row,e.ride) ||
                row.regionOriginalRowIndex!=e.ride.regionOriginalRowIndex }) return false
        entries=entries.map { it.copy(confirmed=true) }
        return true
    }

    fun confirmedSnapshot(): Snapshot = snapshot(entries.indices.toSet(),false)

    private fun snapshot(currentBoxes: Set<Int>, complete: Boolean, currentPresence: Set<Int> = currentBoxes): Snapshot {
        val visible=entries.mapIndexed { index,e ->
            val row=e.ride.copy(screenListIndex=index)
            // Logical map rank/color and original physical row are separate.
            // A positively proved same box remains valid when another map slot
            // is removed; do not synthesize a new physical index or action.
            if (index in currentBoxes) row else row.copy(screenRowY=null, screenPriceLeft=null,
                screenPriceRight=null,screenPriceTop=null,screenPriceBottom=null,farePositionVerified=false,
                regionCaptureComplete=false,selectionPriceLabelVerified=false)
        }
        val deadlines = entries.mapNotNull { e ->
            key(e.ride)?.let { k ->
                val deadline=e.seenAt + (if(e.confirmed) confirmedTtlMs else ttlMs)
                k to if(k in physicalRebindKeys) minOf(deadline,physicalRebindAt) else deadline
            }
        }.toMap()
        val present=visible.filterIndexed { i,_ -> i in currentPresence }.mapNotNull(::key).toSet()
        return Snapshot(visible,visible.filterIndexed { i,_ -> entries[i].confirmed },complete,deadlines,present)
    }
}
