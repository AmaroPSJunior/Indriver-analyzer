package com.uberanalyzer.service

/** Two recent independent observations may corroborate a display, never a physical action. */
internal class StaleVisualAdmission<W, K, P> {
    data class Decision(val show: Boolean, val showPositions: Boolean)
    private data class Reading<W, K, P>(val window: W, val keys: List<K>, val positions: List<P>,
        val capturedAt: Long, val epoch: Long)
    private var prior: Reading<W, K, P>? = null

    fun observe(window: W, keys: List<K>, positions: List<P>, capturedAt: Long, now: Long,
        epoch: Long, currentEpoch: Long): Decision {
        if (keys.isEmpty() || keys.distinct().size != keys.size || positions.size != keys.size ||
            capturedAt <= 0L || now < capturedAt || now - capturedAt > 3000L) {
            clear()
            return Decision(false, false)
        }
        val previous = prior
        prior = Reading(window, keys, positions, capturedAt, epoch)
        val corroborated = previous != null && previous.window == window && previous.keys == keys &&
            previous.epoch == epoch && epoch == currentEpoch &&
            capturedAt > previous.capturedAt && now - previous.capturedAt <= 5000L
        // Repeated OCR positions never prove that a live price marker has not moved.
        return Decision(corroborated, false)
    }

    fun clear() { prior = null }
}
