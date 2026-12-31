package com.uberanalyzer.service

import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor

/** Lookup distinct addresses concurrently; publish completed results without a batch barrier. */
internal class DirectionBatchResolver(private val workers: ExecutorService, private val timeoutMs: Long = 4500) {
    fun <K, V> resolve(
        keys: List<K>, onProgress: (Map<K, V?>) -> Unit = {}, lookup: (K) -> V?
    ): Map<K, V?> {
        val distinct = keys.distinct()
        val completed = LinkedBlockingQueue<FutureTask<V?>>()
        // Queue the cancellable FutureTask itself, rather than a wrapper, so
        // purge removes jobs from a superseded capture before they start.
        val futures: Map<K, FutureTask<V?>> = distinct.associateWith { key ->
            object : FutureTask<V?>(Callable { lookup(key) }) {
                override fun done() { completed.offer(this) }
            }
        }
        val byFuture = futures.entries.associate { it.value to it.key }
        val results = mutableMapOf<K, V?>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        try {
            futures.values.forEach(workers::execute)
            repeat(distinct.size) {
                val remaining = deadline - System.nanoTime()
                val future = completed.poll(remaining.coerceAtLeast(0L), TimeUnit.NANOSECONDS)
                    ?: return distinct.associateWith { results[it] }
                val key = byFuture.getValue(future)
                results[key] = runCatching { future.get() }.getOrNull()
                onProgress(results.toMap())
            }
            return distinct.associateWith { results[it] }
        } finally {
            futures.values.forEach { if (!it.isDone) it.cancel(true) }
            (workers as? ThreadPoolExecutor)?.purge()
        }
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
