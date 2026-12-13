package com.bws.trader.core

/**
 * Strategy versions (same letters as the analyzer's --compare test):
 *  A current rules · B trend filter · C trend + strength · D trailing stop · E trend + strength + trailing stop
 *  F A+ only (E + all 6 points + volume above average + within 10% of the 52-week high), trailing stop
 *  G high win-rate: C entries, quick target 0.5x risk · H high win-rate: F's A+ entries, quick target 0.5x risk.
 * On the app's 15-minute candles: "trend" = price above its 200-candle average (~8 sessions) for the stock AND Nifty;
 * "strength" = the stock beat Nifty over the last RS_BARS candles (~5 sessions). Shorts use the mirror image.
 */
object Strategy {
    const val RS_BARS = 125
    val NAMES = linkedMapOf(
        "A" to "A · Current rules",
        "B" to "B · Trend filter",
        "C" to "C · Trend + strength",
        "D" to "D · Trailing stop",
        "E" to "E · Trend + strength + trailing",
        "F" to "F · A+ only + trailing",
        "G" to "G · High win-rate (quick target)",
        "H" to "H · A+ only + quick target",
    )
    const val QUICK_RR = 0.5
    const val HIGH52_PCT = 10.0

    fun usesTrend(s: String) = s in setOf("B", "C", "E", "F", "G", "H")
    fun usesStrength(s: String) = s in setOf("C", "E", "F", "G", "H")
    fun usesTrailing(s: String) = s in setOf("D", "E", "F")
    fun usesStrict(s: String) = s in setOf("F", "H")
    /** Target as a multiple of the risk: 0.5 for the high win-rate versions G and H, otherwise the normal one. */
    fun rr(s: String, normal: Double) = if (s in setOf("G", "H")) QUICK_RR else normal

    /** Why a new automatic trade would be blocked, or null if the strategy allows it. bench = Nifty candles (null = no benchmark). */
    /** rsBars: strength look-back in candles (125 fifteen-minute candles ≈ 5 sessions; 63 daily candles ≈ 3 months in swing mode). */
    /** daily = candles are daily (swing mode); high52 = 52-week high for 15-minute candles (null = not known, check skipped). */
    fun blockReason(strategy: String, stock: List<Candle>, bench: List<Candle>?, side: String, r: Rules = Rules(),
                    rsBars: Int = RS_BARS, daily: Boolean = false, high52: Double? = null): String? {
        if (!usesTrend(strategy) && !usesStrength(strategy)) return null
        if (stock.size <= r.long) return "not enough candles"
        val long = side == "LONG"
        if (usesStrict(strategy)) {
            val a = Indicators.analyze(stock, r, !daily)
            if (long && a.bull.last() < 6) return "not all 6 points bullish (${a.bull.last()}/6)"
            if (!long && a.bear.last() < 6) return "not all 6 points bearish (${a.bear.last()}/6)"
            val n = r.volLen
            if (stock.size > n) {
                val avg = (stock.size - n until stock.size).sumOf { stock[it].volume } / n
                if (stock.last().volume <= avg) return "volume not above average"
            }
            val hi = if (daily) stock.takeLast(252).maxOf { it.high } else high52
            if (long && hi != null && !hi.isNaN() && hi > 0 && stock.last().close < hi * (1 - HIGH52_PCT / 100))
                return "more than 10% below the 52-week high"
        }
        if (usesTrend(strategy)) {
            val c = DoubleArray(stock.size) { stock[it].close }
            val e = Indicators.ema(c, r.long).last()
            if (long && c.last() <= e) return "stock below its 200-candle average"
            if (!long && c.last() >= e) return "stock above its 200-candle average"
            if (bench != null && bench.size > r.long) {
                val b = DoubleArray(bench.size) { bench[it].close }
                val be = Indicators.ema(b, r.long).last()
                if (long && b.last() <= be) return "Nifty below its 200-candle average"
                if (!long && b.last() >= be) return "Nifty above its 200-candle average"
            }
        }
        if (usesStrength(strategy) && bench != null && stock.size > rsBars && bench.size > rsBars) {
            val sr = stock.last().close / stock[stock.size - 1 - rsBars].close - 1
            val br = bench.last().close / bench[bench.size - 1 - rsBars].close - 1
            val span = if (rsBars == RS_BARS) "~5 sessions" else "~3 months"
            if (long && sr <= br) return "weaker than Nifty over $span"
            if (!long && sr >= br) return "stronger than Nifty over $span"
        }
        return null
    }
}
