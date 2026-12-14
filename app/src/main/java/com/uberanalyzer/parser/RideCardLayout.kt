package com.uberanalyzer.parser

/** Pure geometry so card boundaries can be regression-tested without Android. */
object RideCardLayout {
    data class Line(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun isCardEnd(text: String): Boolean = text.trim().lowercase(java.util.Locale.ROOT) in
        setOf("oferecer", "aceitar", "recusar", "sugerir seu preço", "sugerir seu preco")

    fun group(lines: List<Line>): List<List<Int>> {
        val ordered = lines.indices.sortedWith(compareBy<Int> { lines[it].top }.thenBy { lines[it].left })
        val prices = ordered.filter { RideParser.extractRidePrices(lines[it].text).isNotEmpty() }
        val ratePattern = Regex("(?i)R\\$.*?/\\s*km")
        // A smaller R$/km label alongside a fare often starts a few pixels lower.
        // It belongs to that fare's row, not to a new card. A rate on its own row
        // still separates cards when OCR cannot see the next fare.
        val rates = ordered.filter { rateIndex ->
            val rate = lines[rateIndex]
            rateIndex !in prices && ratePattern.containsMatchIn(rate.text) &&
                prices.count { priceIndex ->
                    val price = lines[priceIndex]
                    val smallerHeight = minOf(rate.bottom - rate.top, price.bottom - price.top).coerceAtLeast(1)
                    val overlap = minOf(rate.bottom, price.bottom) - maxOf(rate.top, price.top)
                    val horizontalGap = maxOf(rate.left - price.right, price.left - rate.right)
                    horizontalGap in 0..(price.bottom - price.top).coerceAtLeast(1) * 4 &&
                        overlap * 2 >= smallerHeight
                } != 1
        }
        val boundaries = (prices.mapIndexed { index, priceIndex ->
            val price = lines[priceIndex]
            val previousBottom = if (index == 0) Int.MIN_VALUE else lines[prices[index - 1]].bottom
            val rate = rates.lastOrNull { lines[it].top > previousBottom && lines[it].top <= price.top &&
                price.top - lines[it].bottom <= (price.bottom - price.top).coerceAtLeast(1) * 4 }
            rate?.let { lines[it].top } ?: (price.top - (price.bottom - price.top).coerceAtLeast(1))
        } + rates.map { lines[it].top }).distinct().sorted()
        return boundaries.mapIndexed { index, top ->
            val bottom = boundaries.getOrElse(index + 1) { Int.MAX_VALUE }
            val group = ordered.filter { lines[it].top >= top && lines[it].top < bottom }
            var hasAddress = false
            val end = group.indexOfFirst { lineIndex ->
                val text = lines[lineIndex].text
                if (RideAddressParser.isAddress(text)) hasAddress = true
                hasAddress && isCardEnd(text)
            }
            if (end >= 0) group.take(end + 1) else group
        }
    }
}
