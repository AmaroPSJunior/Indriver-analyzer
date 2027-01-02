package com.uberanalyzer.service

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Match identity, never the old displayed index, after a fresh screen capture. */
internal object RideSelection {
    fun isFresh(capturedAt: Long, now: Long, invalidatedAt: Long): Boolean =
        capturedAt > 0L && now >= capturedAt && now - capturedAt <= 5000L && invalidatedAt <= capturedAt + 750L

    data class Identity(val pickup: String, val dropoff: String, val price: Double)

    /** Keep only uniquely proven old offers in the new capture's order, with current metrics. */
    fun <T> retainPreviouslyVerified(current: List<T>, previous: List<T>, identity: (T) -> Identity): List<T> {
        val oldKeys = previous.map(identity)
        val newKeys = current.map(identity)
        return current.filter { item ->
            val key = identity(item)
            findUnique(key, oldKeys) != null && findUnique(key, newKeys) != null
        }
    }

    /** Direction lookup results are cumulative per identity. Omission from
     * progress means unresolved, not rejected; an evaluated nonaccepted row
     * removes only that identity. No result survives outside current candidates. */
    fun <T> mergeDirectionProgress(candidates: List<T>, accepted: List<T>, previous: List<T>,
        evaluated: List<Identity>, identity: (T) -> Identity): List<T> {
        val currentKeys=candidates.map(identity)
        val acceptedKeys=accepted.map(identity)
        val previousKeys=previous.map(identity)
        return candidates.mapNotNull { item ->
            val key=identity(item)
            if (findUnique(key,currentKeys)==null) return@mapNotNull null
            findUnique(key,acceptedKeys)?.let(accepted::get)
                ?: item.takeIf { evaluated.none { findUnique(key,listOf(it))!=null } && findUnique(key,previousKeys)!=null }
        }
    }

    fun normalize(address: String): String = Normalizer.normalize(address, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim().replace(Regex("\\s+"), " ")
        .replace(Regex("^r "), "rua ")
        .replace(Regex("^av "), "avenida ")

    /** Visual wording only. The caller must have a unique preceding
     * confirmed identity in the same scope. Never use this to refresh gesture
     * evidence or replace an actual newly read endpoint/price. */
    fun stabilizeVisualText(current:Identity,previous:Identity):Identity {
        fun sameEndpoint(a:String,b:String):Boolean {
            val pa=com.uberanalyzer.parser.RideAddressParser
            val normalized=normalize(a)
            return normalized.length>=5 && normalized==normalize(b) &&
                (pa.isAddress(a) || pa.isArea(a)) && (pa.isAddress(b) || pa.isArea(b)) &&
                pa.isApproximate(a)==pa.isApproximate(b)
        }
        return if(current.price.isFinite() && previous.price.isFinite() &&
            kotlin.math.round(current.price*100)==kotlin.math.round(previous.price*100) &&
            sameEndpoint(current.pickup,previous.pickup) && sameEndpoint(current.dropoff,previous.dropoff))
            current.copy(pickup=previous.pickup,dropoff=previous.dropoff)
        else current
    }

    fun findUnique(target: Identity, candidates: List<Identity>): Int? {
        if (com.uberanalyzer.parser.RideAddressParser.isApproximate(target.pickup) ||
            com.uberanalyzer.parser.RideAddressParser.isApproximate(target.dropoff)) return null
        val pickup = normalize(target.pickup)
        val dropoff = normalize(target.dropoff)
        if (pickup.length < 5 || dropoff.length < 5 || !target.price.isFinite() || target.price <= 0.0) return null
        val matches = candidates.indices.filter {
            normalize(candidates[it].pickup) == pickup && candidates[it].price.isFinite() &&
                abs(candidates[it].price - target.price) < 0.005
        }
        if (matches.any { normalize(candidates[it].dropoff).length < 5 }) return null
        return matches.filter { normalize(candidates[it].dropoff) == dropoff }.singleOrNull()
    }
}
