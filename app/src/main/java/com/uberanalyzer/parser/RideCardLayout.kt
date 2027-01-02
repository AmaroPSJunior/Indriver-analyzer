package com.uberanalyzer.parser

/** Pure geometry so card boundaries can be regression-tested without Android. */
object RideCardLayout {
    data class Line(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

    private val offerAge=Regex("^(?:agora mesmo|[0-9]{1,3}\\s+(?:seg|min)\\.)$",RegexOption.IGNORE_CASE)

    // For minutes the text alone is ambiguous. A genuine passenger reputation
    // on the same footer row supplies the missing semantic context. Decimal
    // digits alone (distance, money or ETA) are not a reputation indicator.
    private val reputation=Regex("^(?:(?:★|⭐|☆)\\s*[1-5](?:[.,][0-9]{1,2})?(?:\\s*\\([0-9]{1,6}\\))?|[1-5][.,][0-9]{1,2}\\s*\\([0-9]{1,6}\\))$")
    private val minuteAge=Regex("^[0-9]{1,3}\\s+min\\.$",RegexOption.IGNORE_CASE)

    /** An isolated right-aligned offer age below both addresses is not ETA.
     * Reject ambiguous body time, mixed labels, multiple candidates or an
     * overlapping box. The text width is allowed to change at a fixed anchor,
     * never the card's price/address geometry. */
    fun offerAgeFooter(group:List<Line>):Line? {
        val addresses=group.filter{RideAddressParser.isAddress(it.text)}
        if(addresses.map{it.text.trim().lowercase(java.util.Locale.ROOT)}.distinct().size<2) return null
        val candidates=group.filter { line->
            if(!offerAge.matches(line.text.trim()) || line.right<=line.left || line.bottom<=line.top ||
                line.top<addresses.maxOf{it.bottom}) return@filter false
            val others=group.filter{it!==line && it.right>it.left && it.bottom>it.top}
            if(others.isEmpty()) return@filter false
            val cardLeft=others.minOf{it.left}
            val cardRight=others.maxOf{it.right}
            val height=line.bottom-line.top
            // Seconds and "Agora mesmo" cannot be a trip-minute duration.
            // A standalone minute label needs unique corroborating reputation
            // in the same footer band, strictly to its left.
            val reputationContext=others.count { label->
                label.right<=line.left && label.top>=addresses.maxOf{it.bottom} &&
                    reputation.matches(label.text.trim()) &&
                    (minOf(line.bottom,label.bottom)-maxOf(line.top,label.top))*2>=minOf(height,label.bottom-label.top)
            }==1
            (!minuteAge.matches(line.text.trim()) || reputationContext) &&
                line.left>=cardLeft+(cardRight-cardLeft)/2 &&
                kotlin.math.abs(line.right-cardRight)<=height &&
                others.none{it.left<line.right && it.right>line.left && it.top<line.bottom && it.bottom>line.top}
        }
        return candidates.singleOrNull()
    }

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
