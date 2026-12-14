package com.bws.trader.core

import java.time.ZoneId

/** One stock in today's movers lists. turnover = traded value today in rupees (price × shares). */
data class Mover(
    val symbol: String, val last: Double, val pct: Double, val turnover: Double,
    val optLabel: String = "", val optPremium: Double = Double.NaN, val lot: Int = 0,   // options tab: suggested CE / PE
)

class MoversResult(val time: Long, val gainers: List<Mover>, val losers: List<Mover>, val active: List<Mover>,
                   val options: List<Mover> = emptyList()) {
    val symbols: Set<String> get() = (gainers + losers + active).map { it.symbol }.toSet()
}

/**
 * Today's biggest gainers, biggest losers and most actively traded stocks (highest value bought and sold),
 * worked out from the 15-minute candles the scanner already downloads (Nifty 100/200/500 + all F&O stocks).
 */
object Movers {
    fun compute(candles: Map<String, List<Candle>>, now: Long, top: Int = 20, skip: (String) -> Boolean = { false },
                zone: ZoneId = IST): MoversResult {
        val latestDay = candles.values.mapNotNull { it.lastOrNull()?.let { c -> localDate(c.time, zone) } }.maxOrNull()
            ?: return MoversResult(now, emptyList(), emptyList(), emptyList())
        val rows = candles.mapNotNull { (s, c) ->
            if (skip(s) || c.isEmpty() || localDate(c.last().time, zone) != latestDay) return@mapNotNull null
            val today = c.filter { localDate(it.time, zone) == latestDay }
            val prev = c.lastOrNull { localDate(it.time, zone) < latestDay }?.close ?: return@mapNotNull null
            if (prev <= 0) return@mapNotNull null
            val last = c.last().close
            Mover(s, last, (last / prev - 1) * 100, today.sumOf { (it.high + it.low + it.close) / 3 * it.volume })
        }
        return MoversResult(
            now,
            rows.filter { it.pct > 0 }.sortedByDescending { it.pct }.take(top),
            rows.filter { it.pct < 0 }.sortedBy { it.pct }.take(top),
            rows.filter { it.turnover > 0 }.sortedByDescending { it.turnover }.take(top),
        )
    }
}
