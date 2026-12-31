package com.uberanalyzer

import java.math.BigDecimal
import java.math.RoundingMode

/** Draft only: opening or cancelling never mutates the stored preference. */
internal class FilterWheelState(original: Double, private val digits: Int, private val fallback: Double) {
    private val originalValue = original.takeIf { it.isFinite() && it >= 0 } ?: fallback
    private val base = BigDecimal.valueOf(originalValue)
    private val scale = maxOf(digits, base.stripTrailingZeros().scale()).coerceAtMost(12)
    private val modulus = BigDecimal.TEN.pow(scale)
    private var whole = base.setScale(0, RoundingMode.DOWN)
    private var part = base.subtract(whole).movePointRight(scale).setScale(0, RoundingMode.DOWN)
    private var changed = false

    fun step(fraction: Boolean, delta: Int) {
        if (delta == 0) return
        val beforeWhole = whole
        val beforePart = part
        if (fraction) {
            part = part.add(BigDecimal.valueOf(delta.toLong())).remainder(modulus)
            if (part.signum() < 0) part = part.add(modulus)
        } else whole = whole.add(BigDecimal.valueOf(delta.toLong())).max(BigDecimal.ZERO)
        if (!whole.add(part.movePointLeft(scale)).toDouble().isFinite()) {
            whole = beforeWhole; part = beforePart; return
        }
        if (whole != beforeWhole || part != beforePart) changed = true
    }

    fun value(): Double = if (!changed) originalValue else whole.add(part.movePointLeft(scale)).toDouble()
    fun fractionDigits() = scale
    fun label(fraction: Boolean, offset: Int): String {
        if (fraction) {
            var n = part.add(BigDecimal.valueOf(offset.toLong())).remainder(modulus)
            if (n.signum() < 0) n = n.add(modulus)
            return n.toPlainString().padStart(scale, '0')
        }
        val n = whole.add(BigDecimal.valueOf(offset.toLong()))
        if (n.signum() < 0) return ""
        return n.toPlainString()
    }
    fun formatted(): String = BigDecimal.valueOf(value()).stripTrailingZeros().let {
        if (it.scale() in -8..12) it.setScale(maxOf(digits, it.scale()), RoundingMode.UNNECESSARY).toPlainString()
        else it.toString()
    }.replace('.', ',')
}
