package com.nuvio.app.features.sportsdetail.internal

import com.nuvio.app.features.sportsdetail.api.WinPoint
import com.nuvio.app.features.sportsdetail.api.WinProbabilityBlock

/**
 * How the win-chance chart is drawn. ONE rule for every platform (Mobile, Desktop, TV, Apple TV); a screen only paints what this says.
 * [leaderSide] is the headline leader ("home" on a tie), so the line ends at the big number. [threeWay] is true for a sport with a draw.
 * [reference] is the dashed reference line in 0..1 plot space: 50 % two-way, an even third three-way (a 45 % leader is then above it).
 */
internal data class WinChanceSpec(val leaderSide: String, val threeWay: Boolean, val headlineDraw: Int?) {
    val reference: Float get() = if (threeWay) 1f / 3f else 0.5f

    companion object {
        /** The legacy home-oriented two-way line; what [ChartMarkers.markers] uses when no spec is given. */
        val HOME_TWO_WAY = WinChanceSpec("home", false, null)
    }
}

/**
 * Pure series/axis decisions for the win-chance chart.
 *  - two-way: plot the LEADER's share (home or 100 - home); reference line 50 %.
 *  - three-way: plot the LEADER's full chance = share x (100 - draw)/100, where a point's `home` is home's share of the non-draw outcomes;
 *    reference line 1/3.
 *  - a point without a draw takes the previous point's draw, a leading gap the first known draw, and none at all the headline's: a three-way
 *    line never falls back to the non-draw share.
 *  - markers use the same plotted value ([valueOf]) and the same reference ([WinChanceSpec.reference]) as the line.
 */
internal object WinChanceSeries {
    /** The chart stays hidden until it has this many points: one point would draw a lone dot, not a line. */
    const val MIN_POINTS = 2

    /** Smallest movement (in percentage points) that is worth a chart: a flat line says nothing. */
    const val MIN_SPAN = 1

    /** 2+ points AND the plotted values (home share, and the draw share when there is one) move by at least [MIN_SPAN] point. */
    fun isVisible(history: List<WinPoint>): Boolean {
        if (history.size < MIN_POINTS) return false
        val home = history.map { it.home }
        val draws = history.mapNotNull { it.draw }
        return (home.max() - home.min() >= MIN_SPAN) || (draws.size >= 2 && draws.max() - draws.min() >= MIN_SPAN)
    }

    fun specOf(w: WinProbabilityBlock): WinChanceSpec {
        val home = w.homePercent.coerceIn(0, 100)
        val draw = w.drawPercent?.coerceIn(0, 100)?.takeIf { it > 0 }
        val away = (w.awayPercent ?: (100 - home - (draw ?: 0))).coerceIn(0, 100)
        val threeWay = draw != null || w.history.any { (it.draw ?: 0) > 0 }
        return WinChanceSpec(if (home >= away) "home" else "away", threeWay, draw)
    }

    /** Time-ordered copy where every point has a draw when the chart is three-way (see the class doc). Two-way: unchanged but sorted. */
    fun withDrawFilled(history: List<WinPoint>, spec: WinChanceSpec): List<WinPoint> {
        val sorted = history.sortedBy { it.t }
        if (!spec.threeWay) return sorted
        val first = sorted.firstOrNull { it.draw != null }?.draw ?: spec.headlineDraw ?: 0
        var last = first
        return sorted.map { p ->
            val d = p.draw ?: last
            last = d
            if (p.draw == d) p else p.copy(draw = d)
        }
    }

    /** The plotted 0..1 value of one point whose draw is already filled. */
    fun valueOf(p: WinPoint, spec: WinChanceSpec): Float {
        val home = p.home.coerceIn(0, 100)
        val share = if (spec.leaderSide == "home") home / 100f else (100 - home) / 100f
        if (!spec.threeWay) return share
        val rest = (100 - (p.draw ?: spec.headlineDraw ?: 0).coerceIn(0, 100)) / 100f
        return share * rest
    }

    /** Values for an already drawn / filled list. */
    fun plot(points: List<WinPoint>, spec: WinChanceSpec): List<Float> = withDrawFilled(points, spec).map { valueOf(it, spec) }

    /** The DRAWN line (at most 120 points, time-ordered): null with fewer than 2 points. Markers sit on exactly these x positions. */
    fun chart(history: List<WinPoint>, spec: WinChanceSpec): List<Float>? =
        GameDetailUiPolicy.chartSeries(withDrawFilled(history, spec))?.map { valueOf(it, spec) }
}

/**
 * The visible y-window of the win-chance chart (DR-67, UX379): scaled to the data so a 52-61 % market is not a flat line across 0-100,
 * but never so tight that noise looks like a swing. One rule for Mobile, Desktop and Apple TV; [low] / [high] are percentage points.
 */
internal data class WinChanceRange(val low: Int, val high: Int) {
    val span: Int get() = high - low

    /** Where a 0..1 plotted [value] sits in this window: 0 = bottom, 1 = top; clamped so an outlier never leaves the chart. */
    fun fractionOf(value: Float): Float = ((value * 100f - low) / span).coerceIn(0f, 1f)

    /** True when the 0..1 [reference] line (the even-chance line) lies inside the window and so may be drawn. */
    fun contains(reference: Float): Boolean = reference * 100f >= low - EPS && reference * 100f <= high + EPS

    companion object {
        const val FULL_SPAN_AT = 60f
        const val MIN_SPAN = 20f
        const val PAD = 3f
        const val SNAP = 5
        private const val EPS = 0.001f
        val FULL = WinChanceRange(0, 100)

        /** [values] are percentage points 0..100 (the plotted 0..1 values times 100). */
        fun forSeries(values: List<Float>): WinChanceRange {
            if (values.isEmpty()) return FULL
            val min = values.min().coerceIn(0f, 100f)
            val max = values.max().coerceIn(0f, 100f)
            if (max - min >= FULL_SPAN_AT) return FULL
            var lo = min - PAD
            var hi = max + PAD
            if (hi - lo < MIN_SPAN) {
                val mid = (min + max) / 2f
                lo = mid - MIN_SPAN / 2f
                hi = mid + MIN_SPAN / 2f
            }
            // Slide the window (never shrink it) when it runs off an edge.
            if (lo < 0f) { hi -= lo; lo = 0f }
            if (hi > 100f) { lo -= hi - 100f; hi = 100f }
            val low = (kotlin.math.floor(lo / SNAP) * SNAP).toInt().coerceAtLeast(0)
            val high = (kotlin.math.ceil(hi / SNAP) * SNAP).toInt().coerceAtMost(100)
            return WinChanceRange(low, high)
        }

        /** Convenience for the plotted 0..1 series. */
        fun forPlot(points: List<Float>): WinChanceRange = forSeries(points.map { it * 100f })
    }
}
