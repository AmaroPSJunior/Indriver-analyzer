package com.uberanalyzer.service

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BoundedWorkWriterTest {
    @Test fun blockedHistoryNeverBlocksProducerAndOverflowIsExplicit() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(2)
        val writer = BoundedWorkWriter<Int>(1) {
            started.countDown()
            release.await(2, TimeUnit.SECONDS)
            done.countDown()
        }
        try {
            assertTrue(writer.submit(1))
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(writer.submit(2))
            assertFalse(writer.submit(3))
            release.countDown()
            assertTrue(done.await(1, TimeUnit.SECONDS))
        } finally { release.countDown(); writer.close() }
    }
    @Test fun pendingIdenticalGroupsCanCombineWithoutDroppingObservations() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(2)
        val written = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val writer = BoundedWorkWriter<List<Int>>(1, combine = { a,b ->
            if (a.size + b.size <= 4) a + b else null
        }) { items ->
            started.countDown()
            release.await(2, TimeUnit.SECONDS)
            written.addAll(items)
            done.countDown()
        }
        try {
            assertTrue(writer.submit(listOf(1)))
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(writer.submit(listOf(2)))
            assertTrue(writer.submit(listOf(3,4)))
            assertFalse(writer.submit(listOf(5,6)))
            release.countDown()
            assertTrue(done.await(1, TimeUnit.SECONDS))
            assertEquals(listOf(1,2,3,4), written)
        } finally { release.countDown(); writer.close() }
    }
}
