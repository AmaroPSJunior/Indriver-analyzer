package com.uberanalyzer.service

import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Same existing OSRM provider as the map. Coordinates only, no names, addresses or fares. */
internal class DirectionRoadLookup {
    private data class Cached(val at: Long, val results: List<DirectionRoadTimes?>)
    private val cache = LinkedHashMap<String, Cached>()
    private var lastRequest = -60_000L

    // Called only from the single Direction executor. One table query covers all visible candidates.
    fun lookup(
        current: DirectionPoint, target: DirectionPoint, rides: List<Pair<DirectionPoint, DirectionPoint>>,
        canSend: () -> Boolean
    ): List<DirectionRoadTimes?> {
        val unknown = List<DirectionRoadTimes?>(rides.size) { null }
        if (rides.isEmpty() || rides.size > 3) return unknown
        val points = listOf(current, target) + rides.flatMap { listOf(it.first, it.second) }
        if (points.any { !it.isValid() }) return unknown
        val path = points.joinToString(";") { "${it.longitude},${it.latitude}" }
        val cell = "${kotlin.math.round(current.latitude * 2_000)}:${kotlin.math.round(current.longitude * 2_000)}:${path.substringAfter(';')}"
        val now = SystemClock.elapsedRealtime()
        cache[cell]?.takeIf { now - it.at in 0..20_000L }?.let { return it.results }
        if (now - lastRequest < 1_100L || !canSend()) return unknown
        lastRequest = now
        var connection: HttpURLConnection? = null
        val result = runCatching {
            connection = (URL("https://router.project-osrm.org/table/v1/driving/$path?annotations=duration")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                setRequestProperty("User-Agent", "inDriveAnalyzer1.0 (Android)")
            }
            val conn = checkNotNull(connection)
            if (conn.responseCode != 200) return@runCatching unknown
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optString("code") != "Ok") return@runCatching unknown
            val from = json.getJSONArray("sources")
            val to = json.getJSONArray("destinations")
            val matrix = json.getJSONArray("durations")
            if (from.length() != points.size || to.length() != points.size || matrix.length() != points.size) return@runCatching unknown
            fun exact(i: Int) = listOf(from, to).all { cols ->
                val d = cols.optJSONObject(i)?.optDouble("distance", Double.NaN) ?: Double.NaN
                d.isFinite() && d in 0.0..100.0
            }
            if (!exact(0) || !exact(1)) return@runCatching unknown
            fun duration(a: Int, b: Int): Double = matrix.optJSONArray(a)?.optDouble(b, Double.NaN) ?: Double.NaN
            val direct = duration(0, 1)
            rides.indices.map { i ->
                val pickup = 2 + i * 2
                val dropoff = pickup + 1
                if (!exact(pickup) || !exact(dropoff)) return@map null
                val legs = listOf(duration(0, pickup), duration(pickup, dropoff), duration(dropoff, 1))
                if (legs.any { !it.isFinite() || it < 0 }) return@map null
                DirectionRoadTimes(direct, legs.sum(), duration(pickup, 1).takeIf { it.isFinite() }, legs[2]).takeIf { it.valid() }
            }
        }.getOrDefault(unknown)
        connection?.disconnect()
        if (cache.size >= 16) cache.remove(cache.keys.first())
        cache[cell] = Cached(now, result)
        return result
    }
}
