package com.uberanalyzer

import org.junit.Assert.*
import org.junit.Test

class PhotoRetryPolicyTest {
    @Test fun retriesAtMostTwiceWithBackoff() {
        assertEquals(150L, PhotoRetryPolicy.nextDelay(0))
        assertEquals(300L, PhotoRetryPolicy.nextDelay(1))
        assertNull(PhotoRetryPolicy.nextDelay(2))
        assertNull(PhotoRetryPolicy.nextDelay(20))
    }
}
