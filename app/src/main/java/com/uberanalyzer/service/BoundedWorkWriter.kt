package com.uberanalyzer.service

import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Slow I/O runs on its own worker; pending adjacent batches can be combined without losing records. */
internal class BoundedWorkWriter<T>(
    private val capacity: Int = 64,
    private val combine: ((T, T) -> T?)? = null,
    private val write: (T) -> Unit
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = ArrayDeque<T>()
    private var draining = false
    private var closed = false

    @Synchronized fun submit(item: T): Boolean {
        if (closed) return false
        val last = pending.peekLast()
        if (last != null) {
            val merged = combine?.invoke(last, item)
            if (merged != null) {
                pending.removeLast()
                pending.addLast(merged)
                return true
            }
        }
        if (pending.size >= capacity) return false
        pending.addLast(item)
        if (!draining) {
            draining = true
            worker.execute(::drain)
        }
        return true
    }

    private fun drain() {
        while (true) {
            val item = synchronized(this) {
                if (pending.isEmpty()) {
                    draining = false
                    return
                }
                pending.removeFirst()
            }
            // A write reports its own failure. One failed batch must not strand pending work.
            runCatching { write(item) }
        }
    }

    /** Accepted batches drain after closure; main never waits on disk. */
    @Synchronized fun close() {
        closed = true
        worker.shutdown()
    }
}

internal object HistoryDiagnostics {
    private val missed = AtomicLong()
    private val failed = AtomicLong()
    fun queueFull(count: Int) { missed.addAndGet(count.toLong()) }
    fun writeFailed(count: Int) { failed.addAndGet(count.toLong()) }
    fun counts(): Pair<Long, Long> = missed.get() to failed.get()
}
