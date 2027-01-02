package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import com.uberanalyzer.parser.RideCardLayout

/**
 * Ephemeral node witnesses for read-only display. A witness is only renewed by
 * an exact, unique current card group from a fresh same-window capture. No
 * old row, fuzzy match or absent line is a proof. Never use for gesture/history.
 */
internal class PositionedCardVisualProof<S>(private val ttlMs: Long=4500L) {
    data class Witness(val row:InDriverRide,val lines:Set<RideCardLayout.Line>,
        val fareText:String,val observedAt:Long)
    private var scope:S?=null
    private var latestAt=0L
    private var records=emptyList<Witness>()

    companion object {
        private fun priceLine(row:InDriverRide, group:List<RideCardLayout.Line>) =
            group.singleOrNull { line -> line.left==row.screenPriceLeft && line.top==row.screenPriceTop &&
                line.right==row.screenPriceRight && line.bottom==row.screenPriceBottom }

        private fun containsIdentity(row:InDriverRide,fareText:String,group:List<RideCardLayout.Line>):Boolean {
            val normalized=RideSelection.normalize(group.joinToString(" "){it.text})
            val pickup=RideSelection.normalize(row.pickupAddress)
            val dropoff=RideSelection.normalize(row.dropoffAddress)
            return pickup.length>=5 && dropoff.length>=5 &&
                normalized.contains(pickup) && normalized.contains(dropoff) &&
                group.any { it.text.trim()==fareText }
        }

        /** Build from one parser result and that exact original nodes sample.
         * Any ambiguous card, duplicate key or incomplete address is excluded. */
        fun build(rows:List<InDriverRide>,groups:List<List<RideCardLayout.Line>>,at:Long):List<Witness> =
            rows.mapNotNull { row ->
                val key=RideVisualQueue.key(row) ?: return@mapNotNull null
                if (!RideVisualQueue.hasPosition(row) || rows.count{RideVisualQueue.key(it)==key}!=1 ||
                    RideAddressParser.isApproximate(row.pickupAddress) ||
                    RideAddressParser.isApproximate(row.dropoffAddress)) return@mapNotNull null
                val group=groups.singleOrNull { priceLine(row,it)!=null } ?: return@mapNotNull null
                val fare=priceLine(row,group)?.text?.trim() ?: return@mapNotNull null
                if (groups.count { containsIdentity(row,fare,it) }!=1 ||
                    !containsIdentity(row,fare,group)) return@mapNotNull null
                Witness(row,group.toSet(),fare,at)
            }

        /** Prove the identical complete card (including price and geometry) in
         * the fresh sample, not merely a matching text string elsewhere. */
        fun reprove(witnesses:List<Witness>,fresh:List<List<RideCardLayout.Line>>,at:Long,ttl:Long=4500L):List<Witness> =
            witnesses.mapNotNull { witness ->
                if(at<witness.observedAt || at-witness.observedAt>=ttl) return@mapNotNull null
                val current=fresh.singleOrNull { it.toSet()==witness.lines && priceLine(witness.row,it)!=null }
                    ?: return@mapNotNull null
                if(fresh.count { containsIdentity(witness.row,witness.fareText,it) }!=1 ||
                    !containsIdentity(witness.row,witness.fareText,current)) return@mapNotNull null
                witness.copy(observedAt=at)
            }
    }

    fun remember(current:S,witnesses:List<Witness>,at:Long) {
        if(at<latestAt) return
        if(scope!=current) {scope=current;records=emptyList()}
        latestAt=at
        val currentKeys=witnesses.mapNotNull{RideVisualQueue.key(it.row)}.toSet()
        records=(records.filter{at-it.observedAt<ttlMs && RideVisualQueue.key(it.row) !in currentKeys}+witnesses)
            .sortedByDescending{it.observedAt}.take(10)
    }

    fun revalidate(current:S,fresh:List<List<RideCardLayout.Line>>,at:Long):List<InDriverRide> {
        if(at<latestAt) return emptyList()
        if(scope!=current) {
            scope=current
            records=emptyList()
            latestAt=at
            return emptyList()
        }
        latestAt=at
        val proved=reprove(records,fresh,at,ttlMs)
        val currentKeys=proved.mapNotNull{RideVisualQueue.key(it.row)}.toSet()
        records=(records.filter{at-it.observedAt<ttlMs && RideVisualQueue.key(it.row) !in currentKeys}+proved)
            .sortedByDescending{it.observedAt}.take(10)
        return proved.map{it.row.copy(regionCaptureComplete=false,selectionPriceLabelVerified=false)}.sortedBy{it.screenRowY}
    }

    fun clear() {scope=null;records=emptyList();latestAt=0L}
}
