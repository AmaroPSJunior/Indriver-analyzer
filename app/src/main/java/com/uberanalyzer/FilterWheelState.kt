package com.uberanalyzer

import com.uberanalyzer.service.RegionRadiusPolicy
import com.uberanalyzer.settings.SettingsManager
import java.math.BigDecimal
import java.math.RoundingMode

/** Draft only: opening or cancelling never mutates the stored preference. */
internal class FilterWheelState private constructor(
    val money: Boolean,
    private var whole: Int,
    private var part: Int = 0,
    val adjustedLegacyValue: Boolean = false
) {
    companion object {
        fun forFare(original: Double): FilterWheelState {
            val valid = original.takeIf { it.isFinite() && it >= 0.0 }
                ?: SettingsManager.DEFAULT_MIN_KM.toDouble()
            val tenths = BigDecimal.valueOf(valid.coerceIn(0.0, 9.9))
                .movePointRight(1).setScale(0, RoundingMode.HALF_UP).intValueExact()
            return FilterWheelState(true, tenths / 10, tenths % 10, original != tenths / 10.0)
        }

        // Each opening starts at five, even when editing an already-active region.
        fun forRegion() = FilterWheelState(false, RegionRadiusPolicy.DEFAULT_RADIUS_KM.toInt())
    }

    private val minWhole = if (money) 0 else 1
    private val maxWhole = if (money) 9 else 15

    fun step(fraction: Boolean, delta: Int) {
        if (fraction) {
            if (money) part = Math.floorMod(part.toLong() + delta, 10L).toInt()
        } else {
            whole = (whole.toLong() + delta).coerceIn(minWhole.toLong(), maxWhole.toLong()).toInt()
        }
    }

    fun value(): Double = if (money) (whole * 10 + part) / 10.0 else whole.toDouble()

    fun label(fraction: Boolean, offset: Int): String {
        if (fraction) return if (money) Math.floorMod(part.toLong() + offset, 10L).toString() else ""
        val n = whole.toLong() + offset
        return if (n in minWhole.toLong()..maxWhole.toLong()) n.toString() else ""
    }

    fun formatted(): String = if (money) "$whole,${part}0" else whole.toString()
}
