package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test

class OfferDismissProgressTest {
    private fun row(key: String, y: Int) = OfferDismissProgress.Row(key, y)

    @Test fun lastSlotRemovalDoesNotPermanentlyBlockNewOffers() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("third", "window", 300, 10, 100)
        assertFalse(ledger.observe("window", listOf(row("first", 100), row("second", 200)), 200))
        assertTrue(ledger.observe("window", listOf(row("first", 100), row("second", 200)), 300))
        assertFalse(ledger.awaitingProgress)
    }

    @Test fun replacementInSameSlotUnlocksAfterFreshCapture() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "window", 100, 10, 100)
        assertFalse(ledger.observe("window", listOf(row("second", 100)), 100))
        assertTrue(ledger.observe("window", listOf(row("second", 100)), 150))
    }

    @Test fun duplicateOrOmittedReadAndCanceledGestureDoNotAuthorizeNext() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "window", 100, 10, 100)
        assertFalse(ledger.observe("window", null, 150))
        assertFalse(ledger.observe("window", listOf(row("first", 100), row("second", 200)), 200))
        assertFalse(ledger.observe("window", listOf(row("second", 200)), 250))
        assertFalse(ledger.observe("window", null, 300))
        assertFalse(ledger.observe("window", listOf(row("second", 200)), 350))
        assertTrue(ledger.observe("window", listOf(row("second", 200)), 400))
    }

    @Test fun rotationRequiresTwoConsistentCompleteFreshCaptures() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "old", 100, 10, 100)
        assertFalse(ledger.observe("new", listOf(row("second", 100)), 200))
        assertFalse(ledger.observe("new", listOf(row("third", 100)), 250))
        assertTrue(ledger.observe("new", listOf(row("third", 100)), 300))
    }

    @Test fun confirmedEmptyReleasesLedgerButUnknownEmptyDoesNot() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("last", "window", 100, 10, 100)
        assertFalse(ledger.observe("window", emptyList(), 200))
        ledger.confirmEmpty()
        assertFalse(ledger.awaitingProgress)
    }
    @Test fun stableUnchangedSlotAllowsOneRetryAndThenOtherOffers() {
        val ledger = OfferDismissProgress<String, String>()
        val rows = listOf(row("first", 100), row("second", 200))
        ledger.record("first", "window", 100, 10, 100)
        assertFalse(ledger.observe("window", rows, 200))
        assertTrue(ledger.observe("window", rows, 300))
        assertTrue(ledger.canAttempt("first"))
        ledger.record("first", "window", 100, 10, 300)
        assertFalse(ledger.observe("window", rows, 400))
        assertTrue(ledger.observe("window", rows, 500))
        assertFalse(ledger.canAttempt("first"))
        assertTrue(ledger.canAttempt("second"))
        ledger.confirmEmpty()
        assertTrue(ledger.canAttempt("first"))
    }

    @Test fun movedRowsRequireStableObservationAndIncompleteRowsBreakProof() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "window", 100, 10, 100)
        assertFalse(ledger.observe("window", listOf(row("first", 200)), 200))
        assertTrue(ledger.observe("window", listOf(row("first", 200)), 300))
        assertTrue(ledger.canAttempt("first"))
        ledger.record("first", "window", 200, 10, 300)
        assertFalse(ledger.observe("window", listOf(row("first", 100)), 400))
        assertFalse(ledger.observe("window", null, 500))
        assertFalse(ledger.observe("window", listOf(row("first", 100)), 600))
        assertTrue(ledger.observe("window", listOf(row("first", 100)), 700))
    }
    @Test fun exhaustedKeyBecomesEligibleOnlyAfterStableAbsence() {
        val ledger = OfferDismissProgress<String, String>()
        val rows = listOf(row("first", 100), row("second", 200))
        ledger.record("first", "window", 100, 10, 100)
        ledger.observe("window", rows, 200)
        ledger.observe("window", rows, 300)
        ledger.record("first", "window", 100, 10, 300)
        ledger.observe("window", rows, 400)
        ledger.observe("window", rows, 500)
        assertFalse(ledger.canAttempt("first"))
        ledger.observe("window", listOf(row("second", 100)), 600)
        assertFalse(ledger.canAttempt("first"))
        ledger.observe("window", null, 700)
        ledger.observe("window", listOf(row("second", 100)), 800)
        assertFalse(ledger.canAttempt("first"))
        ledger.observe("window", listOf(row("second", 100)), 900)
        assertTrue(ledger.canAttempt("first"))
    }

    @Test fun differentWindowEmptyIsNotProofOfPendingRemoval() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "originalWindow", 100, 10, 100)
        ledger.confirmEmptyForWindow("differentWindow")
        assertTrue(ledger.awaitingProgress)
        ledger.confirmEmptyForWindow("originalWindow")
        assertFalse(ledger.awaitingProgress)
    }
    @Test fun shiftedIdentityOrWindowCannotKeepOtherOffersBlocked() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("first", "original", 100, 10, 100)
        val moved = listOf(row("next", 100), row("first", 200))
        assertFalse(ledger.observe("other", moved, 200))
        assertFalse(ledger.canAttempt("next"))
        assertTrue(ledger.observe("other", moved, 300))
        assertTrue(ledger.canAttempt("next"))
        assertFalse(ledger.canAttempt("first"))
        ledger.confirmEmptyForWindow("other")
        assertFalse(ledger.canAttempt("first"))
    }

    @Test fun scrollAbsenceDoesNotResetExhaustedKey() {
        val ledger = OfferDismissProgress<String, String>()
        val rows = listOf(row("first", 100), row("second", 200))
        ledger.record("first", "window", 100, 10, 100, 1)
        ledger.observe("window", rows, 200, 1)
        ledger.observe("window", rows, 300, 1)
        ledger.record("first", "window", 100, 10, 300, 1)
        ledger.observe("window", rows, 400, 1)
        ledger.observe("window", rows, 500, 1)
        ledger.observe("window", listOf(row("second", 100)), 600, 2)
        ledger.observe("window", listOf(row("second", 100)), 700, 2)
        assertFalse(ledger.canAttempt("first"))
        assertTrue(ledger.canAttempt("second"))
    }
    @Test fun provenPrefixAdvancesSequentiallyAfterReplacementButKeepsAttemptCounts() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("A", "window", 100, 10, 100, 1, allowPartialPrefix = true)
        assertTrue(ledger.observe("window", listOf(row("B",100), row("C",200)), 200, 1, completeList = false))
        assertTrue(ledger.canAttempt("B"))
        ledger.record("B", "window", 100, 10, 200, 1, allowPartialPrefix = true)
        assertTrue(ledger.observe("window", listOf(row("C",100), row("D",200)), 300, 1, completeList = false))
        ledger.record("C", "window", 100, 10, 300, 1, allowPartialPrefix = true)
        assertTrue(ledger.observe("window", listOf(row("D",100)), 400, 1, completeList = false))
        assertTrue(ledger.canAttempt("D"))
        ledger.record("A", "window", 100, 10, 400, 1, allowPartialPrefix = true)
        assertTrue(ledger.observe("window", listOf(row("D",100)), 500, 1, completeList = false))
        assertFalse(ledger.canAttempt("A"))
        ledger.observe("window", listOf(row("D",100)), 600, 1, completeList = false)
        ledger.observe("window", listOf(row("D",100)), 700, 1, completeList = false)
        assertFalse(ledger.canAttempt("A"))
    }

    @Test fun partialReadCannotRetireNonFareGestureOrProveSimpleAbsence() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("A", "window", 100, 10, 100, 1)
        assertFalse(ledger.observe("window", listOf(row("B",100)), 200, 1, completeList = false))
        assertFalse(ledger.observe("window", listOf(row("B",100)), 300, 1, completeList = false))
        assertFalse(ledger.canAttempt("B"))
        ledger.confirmEmptyForWindow("window")
        ledger.record("A", "window", 300, 10, 400, 1, allowPartialPrefix = true)
        assertFalse(ledger.observe("window", listOf(row("B",100)), 500, 1, completeList = false))
        assertFalse(ledger.observe("window", null, 550, 1, completeList = false))
        assertFalse(ledger.observe("window", listOf(row("B",100)), 600, 1, completeList = false))
        assertTrue(ledger.observe("window", listOf(row("B",100)), 700, 1, completeList = false))
        assertTrue(ledger.canAttempt("B"))
    }

    @Test fun scrollAndUnchangedOfferDoNotAllowPrematureRetry() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("A", "window", 100, 10, 100, 1, allowPartialPrefix = true)
        assertFalse(ledger.observe("window", listOf(row("A",100),row("B",200)), 200, 2, completeList = false))
        assertTrue(ledger.observe("window", listOf(row("A",100),row("B",200)), 300, 2, completeList = false))
        assertFalse(ledger.canAttempt("A"))
        assertTrue(ledger.canAttempt("B"))
    }
    @Test fun individualRowsWithoutCompletePrefixCannotProveAbsenceButCanProveSlotReplacement() {
        val ledger = OfferDismissProgress<String, String>()
        ledger.record("A", "window", 200, 10, 100, 1, allowPartialPrefix = true)
        assertFalse(ledger.observe("window", listOf(row("B",300)), 200, 1, completeList = false, absenceProofComplete = false))
        assertFalse(ledger.observe("window", listOf(row("B",300)), 300, 1, completeList = false, absenceProofComplete = false))
        assertFalse(ledger.canAttempt("B"))
        assertTrue(ledger.observe("window", listOf(row("B",200)), 400, 1, completeList = false, absenceProofComplete = false))
        assertTrue(ledger.canAttempt("B"))
    }
}
