package com.bws.trader.core

import java.time.ZoneId

/**
 * Chart timeframes (minutes). Yahoo only serves 1, 2, 5, 15 and 30 minute candles, so 3, 10 and 45
 * are built here by joining smaller candles within each day (3 = 3×1, 10 = 2×5, 45 = 3×15).
 */
object Timeframe {
    val CHOICES = listOf(1, 2, 3, 5, 10, 15, 30, 45)

    /** Yahoo interval, Yahoo range and how many of those candles make one candle of [minutes]. */
    fun source(minutes: Int): Triple<String, String, Int> = when (minutes) {
        1 -> Triple("1m", "5d", 1)
        2 -> Triple("2m", "10d", 1)
        3 -> Triple("1m", "5d", 3)
        5 -> Triple("5m", "15d", 1)
        10 -> Triple("5m", "30d", 2)
        30 -> Triple("30m", "60d", 1)
        45 -> Triple("15m", "60d", 3)
        else -> Triple("15m", "20d", 1)
    }

    /**
     * Join candles into [minutes]-candles, starting from each day's first candle. Only finished candles are kept
     * (the one still forming is dropped), like the rest of the app.
     */
    fun aggregate(c: List<Candle>, minutes: Int, nowSec: Long, zone: ZoneId = IST): List<Candle> {
        if (c.isEmpty()) return c
        val span = minutes * 60L
        val out = ArrayList<Candle>()
        var day = ""
        var dayStart = 0L
        var cur: Candle? = null
        var curStart = 0L
        fun flush() { cur?.let { if (curStart + span <= nowSec) out.add(it) }; cur = null }
        for (k in c) {
            val d = localDate(k.time, zone).toString()
            if (d != day) { flush(); day = d; dayStart = k.time }
            val start = dayStart + (k.time - dayStart) / span * span
            val x = cur
            if (x == null || start != curStart) {
                flush()
                cur = Candle(start, k.open, k.high, k.low, k.close, k.volume); curStart = start
            } else {
                cur = Candle(x.time, x.open, maxOf(x.high, k.high), minOf(x.low, k.low), k.close, x.volume + k.volume)
            }
        }
        flush()
        return out
    }
}
