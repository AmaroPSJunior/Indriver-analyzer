package com.uberanalyzer.update

/** Reconcile durable external activity state against Android, never assume onResume means failure. */
internal object UpdateRecoveryPolicy {
    const val EXTERNAL_WAIT_MS = 90_000L
    const val DOWNLOAD_STALL_MS = 45_000L
    const val QUERY_WAIT_MS = 10_000L
    enum class QueryObservation { NULL_CURSOR, EMPTY_CURSOR, EXCEPTION, FAILED, AVAILABLE }
    fun shouldClearDownload(observation: QueryObservation): Boolean =
        observation == QueryObservation.EMPTY_CURSOR || observation == QueryObservation.FAILED
    enum class ExternalPhase { PERMISSION, INSTALLER }
    enum class Outcome { INVALID_RECORD, INSTALLED, READY, PERMISSION_REQUIRED, NOT_INSTALLED, WAITING_PERMISSION, WAITING_INSTALLER }

    fun resolve(phase: ExternalPhase, expectedCode: Long?, installedCode: Long,
                canInstall: Boolean, returned: Boolean, startedAt: Long, now: Long): Outcome {
        if (expectedCode == null) return Outcome.INVALID_RECORD
        if (installedCode >= expectedCode) return Outcome.INSTALLED
        val expired = startedAt <= 0 || now < startedAt || now - startedAt >= EXTERNAL_WAIT_MS
        return when (phase) {
            ExternalPhase.PERMISSION -> when {
                canInstall -> Outcome.READY
                returned || expired -> Outcome.PERMISSION_REQUIRED
                else -> Outcome.WAITING_PERMISSION
            }
            ExternalPhase.INSTALLER -> if (returned || expired) Outcome.NOT_INSTALLED else Outcome.WAITING_INSTALLER
        }
    }

    fun isStalled(lastProgressAt: Long, now: Long): Boolean =
        lastProgressAt > 0 && now >= lastProgressAt && now - lastProgressAt >= DOWNLOAD_STALL_MS

    fun isCurrentQuery(requestId: Long, currentId: Long): Boolean =
        requestId >= 0 && requestId == currentId
}
