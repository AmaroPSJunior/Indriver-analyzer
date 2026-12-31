package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DirectionBatchResolverTest {
    @Test fun resolvesDistinctAddressesTogetherPreservingKeys() {
        val pool = Executors.newFixedThreadPool(3)
        try {
            val simultaneous = CountDownLatch(3)
            val results = DirectionBatchResolver(pool, 1500).resolve(listOf("a", "b", "c", "a")) {
                simultaneous.countDown()
                if (simultaneous.await(1, TimeUnit.SECONDS)) it else null
            }
            assertEquals(mapOf("a" to "a", "b" to "b", "c" to "c"), results)
        } finally { pool.shutdownNow() }
    }

    @Test fun timeoutReturnsCompletedResultsWithoutWaitingForSlowAddress() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = DirectionBatchResolver(pool, 250).resolve(listOf("rapid", "slow")) {
                if (it == "slow") Thread.sleep(3000)
                it
            }
            assertEquals("rapid", results["rapid"])
            assertNull(results["slow"])
        } finally { pool.shutdownNow() }
    }

    @Test fun publishesFastLookupBeforeSlowLookupCanFinish() {
        val pool = Executors.newFixedThreadPool(2)
        val coordinator = Executors.newSingleThreadExecutor()
        val slowStarted = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        val fastPublished = CountDownLatch(1)
        try {
            val result = coordinator.submit<Map<String, String?>> {
                DirectionBatchResolver(pool, 3000).resolve(listOf("slow", "fast"), onProgress = { resolved ->
                    if (resolved["fast"] == "fast" && !resolved.containsKey("slow")) fastPublished.countDown()
                }) {
                    if (it == "slow") { slowStarted.countDown(); releaseSlow.await() }
                    it
                }
            }
            assertTrue(slowStarted.await(1, TimeUnit.SECONDS))
            assertTrue("fast result published while slow is blocked", fastPublished.await(1, TimeUnit.SECONDS))
            assertFalse(result.isDone)
            releaseSlow.countDown()
            assertEquals(mapOf("slow" to "slow", "fast" to "fast"), result.get(2, TimeUnit.SECONDS))
        } finally { releaseSlow.countDown(); coordinator.shutdownNow(); pool.shutdownNow() }
    }

    @Test fun allThreeCandidatePairsCanProgressWhileFirstPairIsBlocked() {
        val pool = Executors.newFixedThreadPool(DirectionBatchResolver.MAX_CONCURRENT_LOOKUPS)
        val coordinator = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(7)
        val releaseFirst = CountDownLatch(1)
        val thirdReady = CountDownLatch(1)
        val keys = listOf("target", "aPickup", "aDropoff", "bPickup", "bDropoff", "cPickup", "cDropoff")
        try {
            val result = coordinator.submit<Map<String, String?>> {
                DirectionBatchResolver(pool, 3000).resolve(keys, onProgress = { resolved ->
                    if (listOf("target", "cPickup", "cDropoff").all { resolved[it] == it } &&
                        !resolved.containsKey("aPickup") && !resolved.containsKey("aDropoff")) thirdReady.countDown()
                }) {
                    started.countDown()
                    if (it.startsWith("a")) releaseFirst.await()
                    it
                }
            }
            assertTrue("every address starts despite blocked first ride", started.await(1, TimeUnit.SECONDS))
            assertTrue("third pair does not wait for first pair", thirdReady.await(1, TimeUnit.SECONDS))
            assertFalse(result.isDone)
            releaseFirst.countDown()
            assertEquals(keys.associateWith { it }, result.get(2, TimeUnit.SECONDS))
        } finally { releaseFirst.countDown(); coordinator.shutdownNow(); pool.shutdownNow() }
    }

    @Test fun failedLookupDoesNotDelayOrEraseOtherResults() {
        val pool = Executors.newFixedThreadPool(3)
        try {
            val updates = mutableListOf<Map<String, String?>>()
            val result = DirectionBatchResolver(pool, 1500).resolve(listOf("ok", "failed", "ok"),
                    onProgress = { updates.add(it) }) {
                if (it == "failed") error("unavailable")
                it
            }
            assertEquals(mapOf("ok" to "ok", "failed" to null), result)
            assertTrue(updates.any { it["ok"] == "ok" })
            assertTrue(updates.any { it.containsKey("failed") && it["failed"] == null })
            assertEquals(2, updates.size)
        } finally { pool.shutdownNow() }
    }

    @Test fun latestPartialProofSurvivesOcrAndReplaysOnlyForCurrentToken() {
        val delivery = DirectionProgressDelivery<List<String>>()
        delivery.offer(1L, listOf("C"), final = false)
        assertNull(delivery.current(1L, capturePending = true))
        delivery.offer(1L, listOf("B", "C"), final = false)
        assertNull(delivery.current(1L, capturePending = true))
        assertEquals(listOf("B", "C"), delivery.current(1L, capturePending = false))
        // Identical fresh capture can apply the same evidence; different token cannot.
        assertEquals(listOf("B", "C"), delivery.current(1L, capturePending = false))
        assertNull(delivery.current(2L, capturePending = false))
        delivery.offer(1L, listOf("A", "B", "C"), final = true)
        assertNull(delivery.current(1L, capturePending = true))
        assertEquals(listOf("A", "B", "C"), delivery.current(1L, capturePending = false))
        assertNull(delivery.current(1L, capturePending = false))
        delivery.offer(2L, listOf("D"), final = false)
        delivery.clear()
        assertNull(delivery.current(2L, capturePending = false))
    }

    @Test fun failedLookupExpiresAndSuccessfulLookupIsReused() {
        var now = 100L
        val cache = DirectionCoordinateCache<String>(clock = { now }, failureTtlMs = 20)
        cache.put("address", null)
        assertNotNull(cache.get("address"))
        assertNull(cache.get("address")?.value)
        now += 21
        assertNull(cache.get("address"))
        cache.put("address", "point")
        now += 21
        assertEquals("point", cache.get("address")?.value)
    }

    @Test fun emptyCaptureNeedsExplicitEvidenceAndNoFare() {
        assertTrue(CaptureEmptyPolicy.confirmed("Nenhuma corrida disponível", 0))
        assertFalse(CaptureEmptyPolicy.confirmed("Buscando corridas", 0))
        assertFalse(CaptureEmptyPolicy.confirmed("Nenhuma corrida disponível R$ 10,00", 0))
        assertFalse(CaptureEmptyPolicy.confirmed("Nenhuma corrida disponível", 1))
        assertFalse(CaptureEmptyPolicy.confirmed("", 0))
    }
}
