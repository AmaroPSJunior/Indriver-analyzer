package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import com.uberanalyzer.parser.RideCardLayout
import com.uberanalyzer.parser.RideParser

/**
 * Ephemeral node witnesses for read-only display. A witness is only renewed by
 * an exact, unique current card group from a fresh same-window capture. No
 * old row, fuzzy match or absent line is a proof. Never use for gesture/history.
 */
internal class PositionedCardVisualProof<S>(private val ttlMs: Long=4500L) {
    data class StableLine(val line:RideCardLayout.Line,val countdown:Boolean,val offerAge:Boolean=false)
    data class Witness(val row:InDriverRide,val lines:List<StableLine>,
        val fareText:String,val observedAt:Long,val membershipAt:Long=observedAt)
    private var scope:S?=null
    private var latestAt=0L
    private var records=emptyList<Witness>()

    companion object {
        // Only an explicitly labelled countdown, never a standalone time,
        // fare, duration/ETA or address. The exact box and label stay in proof.
        private val countdown=Regex("^((?:expira em|oferta expira em|tempo restante da oferta)\\s+)(?:\\d{1,2}:\\d{2}|\\d{1,3}\\s*(?:s|segundos?))$",RegexOption.IGNORE_CASE)
        private fun stableLines(group:List<RideCardLayout.Line>):List<StableLine> {
            val footer=RideCardLayout.offerAgeFooter(group)
            return group.map{line->
                val tick=countdown.matchEntire(line.text.trim())
                when {
                    line===footer -> StableLine(line.copy(text="",left=line.right),false,true)
                    tick!=null -> StableLine(line.copy(text=tick.groupValues[1]),true)
                    else -> StableLine(line,false)
                }
            }.sortedWith(compareBy<StableLine>{it.line.top}.thenBy{it.line.left}.thenBy{it.line.bottom}
                .thenBy{it.line.right}.thenBy{it.line.text}.thenBy{it.countdown}.thenBy{it.offerAge})
        }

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
                Witness(row,stableLines(group),fare,at)
            }

        /** A swipe can clip the neighboring card's price/rate, causing the
         * global group parser to append its remaining nodes to this card.
         * Recover an exact local card only with its proven terminal footer,
         * unchanged price and every stable line at its original geometry.
         * The foreign fragment must be vertically separated from that footer.
         * Nothing is synthesized or renewed from an absent local line. */
        private fun isolatedGroup(witness: Witness, group: List<RideCardLayout.Line>): List<RideCardLayout.Line>? {
            if (priceLine(witness.row,group)==null) return null
            if (stableLines(group)==witness.lines) return group
            if (witness.lines.none { it.offerAge || RideCardLayout.isCardEnd(it.line.text) }) return null
            val top=witness.lines.minOf { it.line.top }
            val bottom=witness.lines.maxOf { it.line.bottom }
            val priceHeight=witness.row.screenPriceBottom!!-witness.row.screenPriceTop!!
            val own=group.filter { it.top<bottom && it.bottom>top }
            if (own.size==group.size || own.isEmpty() ||
                group.any { it !in own && it.top<bottom+priceHeight } ||
                stableLines(own)!=witness.lines || priceLine(witness.row,own)==null) return null
            return own
        }

        /** Visual-only reconciliation. A locally complete unchanged card is
         * stronger evidence of its own identity than a global parser block
         * contaminated by a different card. Keep unrelated parsed cards and
         * reject overlapping/ambiguous candidates; never admit this for actions. */
        fun mergeLocalProofs(parsed: List<InDriverRide>, proved: List<InDriverRide>): List<InDriverRide> {
            fun overlaps(a:InDriverRide,b:InDriverRide):Boolean {
                val al=a.screenPriceLeft ?: return false
                val ar=a.screenPriceRight ?: return false
                val at=a.screenPriceTop ?: return false
                val ab=a.screenPriceBottom ?: return false
                val bl=b.screenPriceLeft ?: return false
                val br=b.screenPriceRight ?: return false
                val bt=b.screenPriceTop ?: return false
                val bb=b.screenPriceBottom ?: return false
                return al<br && ar>bl && at<bb && ab>bt
            }
            val accepted=proved.filter { r->RideVisualQueue.hasPosition(r) &&
                proved.count{RideVisualQueue.key(it)==RideVisualQueue.key(r)}==1 &&
                proved.none{it!==r && overlaps(it,r)} }
            return (accepted+parsed.filter { row ->
                accepted.none { RideVisualQueue.key(it)==RideVisualQueue.key(row) || overlaps(it,row) }
            }).sortedBy{it.screenRowY}
        }

        /** Prove the identical complete LOCAL card, including price and
         * geometry, from a fresh sample, not merely matching text elsewhere. */
        fun reprove(witnesses:List<Witness>,fresh:List<List<RideCardLayout.Line>>,at:Long,ttl:Long=4500L):List<Witness> =
            witnesses.mapNotNull { witness ->
                if(at<witness.membershipAt || at-witness.membershipAt>=ttl) return@mapNotNull null
                val current=fresh.mapNotNull{isolatedGroup(witness,it)}.singleOrNull()
                    ?: return@mapNotNull null
                if(fresh.count { containsIdentity(witness.row,witness.fareText,it) }!=1 ||
                    !containsIdentity(witness.row,witness.fareText,current)) return@mapNotNull null
                witness.copy(observedAt=at,membershipAt=at)
            }
    }

    fun remember(current:S,witnesses:List<Witness>,at:Long) {
        if(at<latestAt) return
        if(scope!=current) {scope=current;records=emptyList()}
        latestAt=at
        val currentKeys=witnesses.mapNotNull{RideVisualQueue.key(it.row)}.toSet()
        records=(records.filter{at-it.membershipAt<ttlMs && RideVisualQueue.key(it.row) !in currentKeys}+witnesses)
            .sortedByDescending{it.membershipAt}.take(10)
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
        records=(records.filter{at-it.membershipAt<ttlMs && RideVisualQueue.key(it.row) !in currentKeys}+proved)
            .sortedByDescending{it.membershipAt}.take(10)
        return proved.map{it.row.copy(regionCaptureComplete=false,selectionPriceLabelVerified=false)}.sortedBy{it.screenRowY}
    }

    /** Membership is not price-box placement. During a horizontal swipe
     * both route addresses may remain positively visible at the same physical
     * vertical row while the fare anchor is clipped. Renew ONLY that existing
     * confirmed map identity, never its price/position/gesture evidence.
     * Ambiguous route pairs, changed fares, vertical motion or absence fail closed. */
    fun revalidateMembership(current:S,lines:List<RideCardLayout.Line>,at:Long):Set<RideVisualQueue.Key> {
        if(scope!=current || at<latestAt) return emptySet()
        latestAt=at
        val keys=records.mapNotNull{witness ->
            val key=RideVisualQueue.key(witness.row) ?: return@mapNotNull null
            if(at-witness.membershipAt>=ttlMs ||
                records.count{r->RideVisualQueue.key(r.row)?.let{it.pickup==key.pickup && it.dropoff==key.dropoff}==true}!=1)
                return@mapNotNull null
            fun shiftedAddress(address:String):Int? {
                val old=witness.lines.map{it.line}.singleOrNull{RideSelection.normalize(it.text)==address} ?: return null
                val fresh=lines.singleOrNull{RideSelection.normalize(it.text)==address} ?: return null
                if(fresh.top!=old.top || fresh.bottom!=old.bottom || fresh.right-fresh.left!=old.right-old.left ||
                    fresh.right<=fresh.left || fresh.bottom<=fresh.top) return null
                return fresh.left-old.left
            }
            val dx=shiftedAddress(key.pickup) ?: return@mapNotNull null
            if(shiftedAddress(key.dropoff)!=dx) return@mapNotNull null
            val fares=lines.filter{line->line.top<witness.row.screenPriceBottom!! &&
                line.bottom>witness.row.screenPriceTop!! && RideParser.extractRidePrices(line.text).isNotEmpty()}
            if(fares.size>1 || fares.any{it.text.trim()!=witness.fareText}) return@mapNotNull null
            key
        }.toSet()
        records=records.map{witness->if(RideVisualQueue.key(witness.row) in keys)
            witness.copy(membershipAt=at) else witness}.filter{at-it.membershipAt<ttlMs}
        return keys
    }

    fun forget(keys:Set<RideVisualQueue.Key>) {
        records=records.filter{RideVisualQueue.key(it.row) !in keys}
    }

    fun hasWitnesses():Boolean = records.isNotEmpty()

    fun clear() {scope=null;records=emptyList();latestAt=0L}
}
