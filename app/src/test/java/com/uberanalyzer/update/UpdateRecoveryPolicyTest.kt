package com.uberanalyzer.update

import org.junit.Assert.*
import org.junit.Test
import com.uberanalyzer.update.UpdateRecoveryPolicy.ExternalPhase
import com.uberanalyzer.update.UpdateRecoveryPolicy.Outcome

class UpdateRecoveryPolicyTest {
    private fun resolve(phase: ExternalPhase, installed: Long = 15901, permitted: Boolean = true,
                        returned: Boolean = false, now: Long = 1000, started: Long = 100) =
        UpdateRecoveryPolicy.resolve(phase, 16001, installed, permitted, returned, started, now)

    @Test fun multiResumeDoesNotMistakeActiveInstallerForFailure() {
        assertEquals(Outcome.WAITING_INSTALLER, resolve(ExternalPhase.INSTALLER))
        assertEquals(Outcome.INSTALLED, resolve(ExternalPhase.INSTALLER, installed = 16001))
    }

    @Test fun explicitResultOrTimeoutAllowsRetryWithoutRelaunching() {
        assertEquals(Outcome.NOT_INSTALLED, resolve(ExternalPhase.INSTALLER, returned = true))
        assertEquals(Outcome.NOT_INSTALLED, resolve(ExternalPhase.INSTALLER,
            now = 100 + UpdateRecoveryPolicy.EXTERNAL_WAIT_MS))
        assertEquals(Outcome.NOT_INSTALLED, resolve(ExternalPhase.INSTALLER, now = 10, started = 100))
    }

    @Test fun permissionReconcilesWithoutOnResumeAndRequiresExplicitRetryWhenDenied() {
        assertEquals(Outcome.READY, resolve(ExternalPhase.PERMISSION))
        assertEquals(Outcome.WAITING_PERMISSION, resolve(ExternalPhase.PERMISSION, permitted = false))
        assertEquals(Outcome.PERMISSION_REQUIRED, resolve(ExternalPhase.PERMISSION, permitted = false, returned = true))
        assertEquals(Outcome.PERMISSION_REQUIRED, resolve(ExternalPhase.PERMISSION, permitted = false,
            now = 100 + UpdateRecoveryPolicy.EXTERNAL_WAIT_MS))
    }

    @Test fun invalidRecordNeverClaimsSuccess() {
        assertEquals(Outcome.INVALID_RECORD, UpdateRecoveryPolicy.resolve(ExternalPhase.INSTALLER, null, 15901, true, false, 100, 200))
    }

    @Test fun pausedDownloadRetainsIdWhileProgressStalls() {
        assertFalse(UpdateRecoveryPolicy.isStalled(100, 101))
        assertTrue(UpdateRecoveryPolicy.isStalled(100, 100 + UpdateRecoveryPolicy.DOWNLOAD_STALL_MS))
        assertFalse(UpdateRecoveryPolicy.isStalled(100, 99))
        assertFalse(UpdateRecoveryPolicy.isStalled(0, 100000))
    }

    @Test fun onlyConfirmedMissingOrTerminalFailureClearsDownload() {
        assertFalse(UpdateRecoveryPolicy.shouldClearDownload(UpdateRecoveryPolicy.QueryObservation.NULL_CURSOR))
        assertFalse(UpdateRecoveryPolicy.shouldClearDownload(UpdateRecoveryPolicy.QueryObservation.EXCEPTION))
        assertFalse(UpdateRecoveryPolicy.shouldClearDownload(UpdateRecoveryPolicy.QueryObservation.AVAILABLE))
        assertTrue(UpdateRecoveryPolicy.shouldClearDownload(UpdateRecoveryPolicy.QueryObservation.EMPTY_CURSOR))
        assertTrue(UpdateRecoveryPolicy.shouldClearDownload(UpdateRecoveryPolicy.QueryObservation.FAILED))
    }

    @Test fun staleQueryCannotCompleteCanceledOrReplacedDownload() {
        assertTrue(UpdateRecoveryPolicy.isCurrentQuery(8, 8))
        assertFalse(UpdateRecoveryPolicy.isCurrentQuery(8, -1))
        assertFalse(UpdateRecoveryPolicy.isCurrentQuery(8, 9))
        assertFalse(UpdateRecoveryPolicy.isCurrentQuery(-1, -1))
    }
}
