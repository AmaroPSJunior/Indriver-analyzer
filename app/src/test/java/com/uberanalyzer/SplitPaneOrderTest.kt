package com.uberanalyzer

import org.junit.Assert.assertEquals
import org.junit.Test

class SplitPaneOrderTest {
    private val left = SplitPaneBounds(0, 20, 520, 740)
    private val right = SplitPaneBounds(540, 20, 1200, 740)

    @Test fun identifiesBothLandscapeOrdersDespiteUnequalWidths() {
        assertEquals(SplitPaneOrder.CORRECT, SplitPaneOrder.classify(right, left))
        assertEquals(SplitPaneOrder.REVERSED, SplitPaneOrder.classify(left, right))
    }

    @Test fun ignoresPortraitAndUnrelatedOrUnstableGeometry() {
        val lower = SplitPaneBounds(0, 760, 520, 1024)
        val overlapping = SplitPaneBounds(400, 20, 1200, 740)
        val empty = SplitPaneBounds(0, 0, 0, 0)
        assertEquals(SplitPaneOrder.VERTICAL, SplitPaneOrder.classify(left, lower))
        assertEquals(SplitPaneOrder.UNKNOWN, SplitPaneOrder.classify(left, overlapping))
        assertEquals(SplitPaneOrder.UNKNOWN, SplitPaneOrder.classify(left, null))
        assertEquals(SplitPaneOrder.UNKNOWN, SplitPaneOrder.classify(empty, right))
    }
}
