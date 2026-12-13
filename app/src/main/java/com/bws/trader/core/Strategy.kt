package com.bws.trader.core

/**
 * Strategy versions (same letters as the analyzer's --compare test):
 *  A current rules · B trend filter · C trend + strength · D trailing stop · E trend + strength + trailing stop.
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
    )

    fun usesTrend(s: String) = s in setOf("B", "C", "E")
    fun usesStrength(s: String) = s in setOf("C", "E")
    fun usesTrailing(s: String) = s in setOf("D", "E")

    /** Why a new automatic trade would be blocked, or null if the strategy allows it. bench = Nifty candles (null = no benchmark). */
    /** rsBars: strength look-back in candles (125 fifteen-minute candles ≈ 5 sessions; 63 daily candles ≈ 3 months in swing mode). */
    fun blockReason(strategy: String, stock: List<Candle>, bench: List<Candle>?, side: String, r: Rules = Rules(),
                    rsBars: Int = RS_BARS): String? {
        if (!usesTrend(strategy) && !usesStrength(strategy)) return null
        if (stock.size <= r.long) return "not enough candles"
        val long = side == "LONG"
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
