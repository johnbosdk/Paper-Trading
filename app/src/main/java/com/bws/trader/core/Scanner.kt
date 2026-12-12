package com.bws.trader.core

import java.time.ZoneId

/** A stock in an automatic BUY list. */
data class ScanHit(
    val symbol: String,
    val action: String,          // BUY NOW (fired on the last candle) or HOLD (fired earlier in the session)
    val signalTime: Long,        // start time of the candle where BUY fired
    val close: Double,
    val prevClose: Double,
    val bull: Int,
    val rsi: Double,
    val stop: Double,
    val target: Double,
    val isFno: Boolean,
    val optLabel: String = "",   // suggested option for F&O names, e.g. "RELIANCE 29 DEC 1300 CE"
    val optPremium: Double = 0.0,
    val lotSize: Int = 0,
    val entry: Double = Double.NaN,      // suggested "buy at" price (a little below the current price)
) {
    val changePct: Double get() = if (prevClose > 0) (close / prevClose - 1) * 100 else 0.0
}

object Scanner {
    /**
     * Returns a hit if a BUY signal fired during the latest session in the data (today while the market is open,
     * the last trading day after the close) and is still in force (no SELL since).
     */
    fun buyHit(symbol: String, c: List<Candle>, r: Rules = Rules(), zone: ZoneId = IST, isFno: Boolean = false): ScanHit? {
        if (c.size <= r.long) return null
        val a = Indicators.analyze(c, r, true, zone)
        val m = Indicators.marks(a.state)
        if (m.regime.last() != 1) return null
        val lastDay = localDate(c.last().time, zone)
        var i = c.size - 1
        while (i >= 0 && m.event[i] != 1) i--
        if (i < 0 || localDate(c[i].time, zone) != lastDay) return null
        val last = c.last()
        val prevClose = c.lastOrNull { localDate(it.time, zone) < lastDay }?.close ?: c.first().open
        val risk = r.slMult * a.atr.last()
        val entry = last.close - r.pullbackAtr * a.atr.last()
        return ScanHit(
            symbol, if (i == c.size - 1) "BUY NOW" else "HOLD", c[i].time, last.close, prevClose,
            a.bull.last(), a.rsi.last(), entry - risk, entry + r.rr * risk, isFno, entry = entry,
        )
    }
}

/** Parses NSE index constituent files such as ind_nifty200list.csv (columns include "Symbol"). */
object IndexListParser {
    fun parse(csv: String): List<String> {
        val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
        require(lines.isNotEmpty()) { "Empty index list" }
        val header = lines[0].split(',').map { it.trim().trim('"').uppercase() }
        val c = header.indexOf("SYMBOL")
        require(c >= 0) { "No Symbol column in index list" }
        return lines.drop(1).mapNotNull { l ->
            val f = l.split(',')
            f.getOrNull(c)?.trim()?.trim('"')?.uppercase()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }
}
