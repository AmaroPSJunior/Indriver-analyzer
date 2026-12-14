package com.uberanalyzer.ocr

import org.junit.Assert.*
import org.junit.Test

class RideWindowCaptureTest {
    @Test fun cropsRightSideWindowAndRestoresScreenCoordinates() {
        val crop = RideWindowCapture.Box(640, 80, 1280, 720).clip(1280, 800)!!
        assertEquals(RideWindowCapture.Box(640, 80, 1280, 720), crop)
        assertEquals(RideWindowCapture.Box(650, 100, 740, 135),
            crop.toScreen(RideWindowCapture.Box(10, 20, 100, 55)))
    }

    @Test fun clipsOversizedBoundsAndRejectsCompletelyOffScreenWindow() {
        assertEquals(RideWindowCapture.Box(0, 0, 500, 800),
            RideWindowCapture.Box(-10, -20, 500, 900).clip(1000, 800))
        assertNull(RideWindowCapture.Box(1100, 0, 1500, 500).clip(1000, 800))
    }
}
