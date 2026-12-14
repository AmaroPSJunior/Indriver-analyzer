package com.uberanalyzer.ocr

/** The OCR recognizer sees only the selected window; results retain device-screen coordinates. */
internal object RideWindowCapture {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun clip(width: Int, height: Int): Box? {
            if (width <= 0 || height <= 0) return null
            val clipped = Box(left.coerceIn(0, width), top.coerceIn(0, height),
                right.coerceIn(0, width), bottom.coerceIn(0, height))
            return clipped.takeIf { it.left < it.right && it.top < it.bottom }
        }

        fun toScreen(relative: Box): Box = Box(
            relative.left + left, relative.top + top, relative.right + left, relative.bottom + top
        )
    }
}
