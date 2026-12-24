package com.uberanalyzer.service

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor

/** Resolve one captured batch, deduplicating its inputs and bounding total wait. */
internal class DirectionBatchResolver(private val workers: ExecutorService, private val timeoutMs: Long = 4500) {
    fun <K, V> resolve(keys: List<K>, lookup: (K) -> V?): Map<K, V?> {
        val distinct = keys.distinct()
        val futures = workers.invokeAll(distinct.map { key -> Callable { lookup(key) } }, timeoutMs, TimeUnit.MILLISECONDS)
        // invokeAll cancels jobs outside the deadline; discard canceled queue entries.
        (workers as? ThreadPoolExecutor)?.purge()
        return distinct.zip(futures.map { future ->
            if (future.isCancelled) null else runCatching { future.get() }.getOrNull()
        }).toMap()
    }
}

/** Negative results expire; transient network failures must never become permanent. */
internal class DirectionCoordinateCache<T>(
    private val clock: () -> Long,
    private val failureTtlMs: Long = 20_000L,
    private val successTtlMs: Long = 1_800_000L,
    private val maxEntries: Int = 256
) {
    data class Entry<T>(val value: T?, val expiresAt: Long)
    private val entries = LinkedHashMap<String, Entry<T>>(16, 0.75f, true)

    @Synchronized fun get(key: String): Entry<T>? {
        val entry = entries[key] ?: return null
        if (clock() >= entry.expiresAt) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized fun put(key: String, value: T?) {
        entries[key] = Entry(value, clock() + if (value == null) failureTtlMs else successTtlMs)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}

/** No parsed cards is not evidence of an empty list. Require an explicit visible empty state. */
internal object CaptureEmptyPolicy {
    private val emptyLine = Regex("(?i)^(?:nenhuma (?:corrida|viagem|solicitação)(?: de viagem)?(?: disponível| encontrada)?|sem (?:corridas|viagens|solicitações)(?: disponíveis)?)[.!]?$")
    private val fare = Regex("(?i)R\\s*\\$\\s*\\d")
    fun confirmed(text: String, rideCount: Int): Boolean =
        rideCount == 0 && !fare.containsMatchIn(text) && text.lineSequence().any { emptyLine.matches(it.trim()) }
}


/** Shared native fallback lock: parallel Android geocoding never multiplies public request rate. */
internal object PublicGeocoderThrottle {
    val lock = Any()
    private var lastStartNanos = 0L

    @Throws(InterruptedException::class)
    fun awaitSlot() {
        check(Thread.holdsLock(lock))
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (lastStartNanos != 0L) {
            val remaining = 1_050_000_000L - (System.nanoTime() - lastStartNanos)
            if (remaining > 0) Thread.sleep((remaining + 999_999L) / 1_000_000L)
        }
        lastStartNanos = System.nanoTime()
    }
}
