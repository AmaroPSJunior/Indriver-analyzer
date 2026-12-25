package com.uberanalyzer

/** Bound retry work for each live photo binding; subsequent captures may rebind. */
internal object PhotoRetryPolicy {
    fun nextDelay(attempt: Int): Long? = when (attempt) {
        0 -> 150L
        1 -> 300L
        else -> null
    }
}
