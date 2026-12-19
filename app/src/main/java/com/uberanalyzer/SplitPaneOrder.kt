package com.uberanalyzer

internal data class SplitPaneBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val valid get() = left < right && top < bottom
}

internal enum class SplitPaneOrder {
    CORRECT, REVERSED, VERTICAL, UNKNOWN;

    companion object {
        fun classify(analyzer: SplitPaneBounds?, inDrive: SplitPaneBounds?): SplitPaneOrder {
            if (analyzer?.valid != true || inDrive?.valid != true) return UNKNOWN
            val verticalOverlap = minOf(analyzer.bottom, inDrive.bottom) - maxOf(analyzer.top, inDrive.top)
            val minHeight = minOf(analyzer.bottom - analyzer.top, inDrive.bottom - inDrive.top)
            if (verticalOverlap >= minHeight / 2 && verticalOverlap > 0) {
                if (inDrive.right <= analyzer.left) return CORRECT
                if (analyzer.right <= inDrive.left) return REVERSED
            }
            val horizontalOverlap = minOf(analyzer.right, inDrive.right) - maxOf(analyzer.left, inDrive.left)
            if (horizontalOverlap > 0 && (analyzer.bottom <= inDrive.top || inDrive.bottom <= analyzer.top)) {
                return VERTICAL
            }
            return UNKNOWN
        }
    }
}
