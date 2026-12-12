package com.bws.trader.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max

val IST: ZoneId = ZoneId.of("Asia/Kolkata")

fun localDate(epochSec: Long, zone: ZoneId = IST): LocalDate = Instant.ofEpochSecond(epochSec).atZone(zone).toLocalDate()

fun minuteOfDay(epochSec: Long, zone: ZoneId = IST): Int {
    val z = Instant.ofEpochSecond(epochSec).atZone(zone)
    return z.hour * 60 + z.minute
}

/** One candle. time = candle START, epoch seconds. */
data class Candle(
    val time: Long, val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double,
)

/** Same settings as BuyWaitSell_Indicator.pine and india_stocks_analyzer.py */
data class Rules(
    val fast: Int = 20, val slow: Int = 50, val long: Int = 200,
    val rsiLen: Int = 14, val rsiBuy: Double = 55.0, val rsiSell: Double = 45.0,
    val rsiOB: Double = 75.0, val rsiOS: Double = 25.0,
    val macdFast: Int = 12, val macdSlow: Int = 26, val macdSig: Int = 9,
    val stFactor: Double = 3.0, val stAtr: Int = 10,
    val volLen: Int = 20, val volMult: Double = 1.5,
    val atrLen: Int = 14, val slMult: Double = 1.5, val rr: Double = 2.0,
    val need: Int = 4,
    val pullbackAtr: Double = 0.5,      // suggested limit entry: this many ATRs better than the current price
)

class Analysis(
    val state: IntArray, val bull: IntArray, val bear: IntArray,
    val rsi: DoubleArray, val atr: DoubleArray, val volSpike: BooleanArray,
)

/** What the watchlist shows for one stock. signal: 1 BUY NOW, -1 SELL NOW, 0 WAIT */
data class SignalRow(
    val symbol: String, val close: Double, val prevClose: Double, val signal: Int,
    val bull: Int, val bear: Int, val rsi: Double, val stop: Double, val target: Double,
    val volSpike: Boolean, val barTime: Long, val newSignal: Boolean, val atr: Double,
    val action: String = "",            // BUY NOW / HOLD / SELL NOW / STAY OUT / WAIT
    val entry: Double = Double.NaN,     // suggested limit price: buy a little lower (or sell a little higher for shorts)
) {
    val isShortPlan: Boolean get() = signal == -1 || action == "STAY OUT"
    val change: Double get() = if (prevClose > 0) close - prevClose else 0.0
    val changePct: Double get() = if (prevClose > 0) (close / prevClose - 1) * 100 else 0.0
}

object Indicators {
    fun ema(x: DoubleArray, n: Int) = smooth(x, 2.0 / (n + 1))
    fun rma(x: DoubleArray, n: Int) = smooth(x, 1.0 / n)

    /** pandas ewm(adjust=False): leading NaNs stay NaN, series starts at the first valid value. */
    private fun smooth(x: DoubleArray, a: Double): DoubleArray {
        val out = DoubleArray(x.size) { Double.NaN }
        var prev = Double.NaN
        for (i in x.indices) {
            val v = x[i]
            if (v.isNaN()) { out[i] = prev; continue }
            prev = if (prev.isNaN()) v else a * v + (1 - a) * prev
            out[i] = prev
        }
        return out
    }

    /** TradingView ta.supertrend direction: -1 = uptrend, 1 = downtrend */
    fun supertrendDir(h: DoubleArray, l: DoubleArray, c: DoubleArray, atr: DoubleArray, factor: Double): DoubleArray {
        val n = c.size
        val fu = DoubleArray(n) { Double.NaN }
        val fl = DoubleArray(n) { Double.NaN }
        val d = DoubleArray(n) { 1.0 }
        for (i in 0 until n) {
            if (atr[i].isNaN()) continue
            val hl2 = (h[i] + l[i]) / 2
            val upB = hl2 + factor * atr[i]
            val loB = hl2 - factor * atr[i]
            if (i == 0 || fu[i - 1].isNaN()) { fu[i] = upB; fl[i] = loB; d[i] = 1.0; continue }
            fl[i] = if (loB > fl[i - 1] || c[i - 1] < fl[i - 1]) loB else fl[i - 1]
            fu[i] = if (upB < fu[i - 1] || c[i - 1] > fu[i - 1]) upB else fu[i - 1]
            d[i] = if (d[i - 1] == 1.0) (if (c[i] > fu[i]) -1.0 else 1.0) else (if (c[i] < fl[i]) 1.0 else -1.0)
        }
        return d
    }

    fun analyze(c: List<Candle>, r: Rules = Rules(), intraday: Boolean = true, zone: ZoneId = IST): Analysis {
        val n = c.size
        val close = DoubleArray(n) { c[it].close }
        val high = DoubleArray(n) { c[it].high }
        val low = DoubleArray(n) { c[it].low }
        val vol = DoubleArray(n) { c[it].volume }

        val emaF = ema(close, r.fast); val emaS = ema(close, r.slow); val emaT = ema(close, r.long)

        val up = DoubleArray(n) { Double.NaN }; val dn = DoubleArray(n) { Double.NaN }
        for (i in 1 until n) { val d = close[i] - close[i - 1]; up[i] = max(d, 0.0); dn[i] = max(-d, 0.0) }
        val ru = rma(up, r.rsiLen); val rd = rma(dn, r.rsiLen)
        val rsi = DoubleArray(n) { i -> if (rd[i].isNaN() || rd[i] == 0.0 || ru[i].isNaN()) 100.0 else 100 - 100 / (1 + ru[i] / rd[i]) }

        val mF = ema(close, r.macdFast); val mS = ema(close, r.macdSlow)
        val macd = DoubleArray(n) { mF[it] - mS[it] }
        val sig = ema(macd, r.macdSig)

        val tr = DoubleArray(n) { i ->
            if (i == 0) high[0] - low[0]
            else maxOf(high[i] - low[i], abs(high[i] - close[i - 1]), abs(low[i] - close[i - 1]))
        }
        val atr = rma(tr, r.atrLen)
        val stDir = supertrendDir(high, low, close, rma(tr, r.stAtr), r.stFactor)

        val vwap = DoubleArray(n)
        var day: LocalDate? = null; var pv = 0.0; var vv = 0.0
        for (i in 0 until n) {
            val tp = (high[i] + low[i] + close[i]) / 3
            if (!intraday) { vwap[i] = tp; continue }
            val d = localDate(c[i].time, zone)
            if (d != day) { day = d; pv = 0.0; vv = 0.0 }
            pv += tp * vol[i]; vv += vol[i]
            vwap[i] = if (vv > 0) pv / vv else tp
        }

        val volSpike = BooleanArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            sum += vol[i]
            if (i >= r.volLen) sum -= vol[i - r.volLen]
            if (i >= r.volLen - 1) volSpike[i] = vol[i] > sum / r.volLen * r.volMult
        }

        val bull = IntArray(n); val bear = IntArray(n); val state = IntArray(n)
        for (i in 0 until n) {
            var b = 0; var s = 0
            if (emaF[i] > emaS[i]) b++; if (emaF[i] < emaS[i]) s++
            if (close[i] > emaT[i]) b++; if (close[i] < emaT[i]) s++
            if (rsi[i] > r.rsiBuy) b++; if (rsi[i] < r.rsiSell) s++
            if (macd[i] > sig[i]) b++; if (macd[i] < sig[i]) s++
            if (stDir[i] < 0) b++; if (stDir[i] > 0) s++
            if (close[i] > vwap[i]) b++; if (close[i] < vwap[i]) s++
            bull[i] = b; bear[i] = s
            state[i] = when {
                i < r.long -> 0
                b >= r.need && rsi[i] < r.rsiOB -> 1
                s >= r.need && rsi[i] > r.rsiOS -> -1
                else -> 0
            }
        }
        return Analysis(state, bull, bear, rsi, atr, volSpike)
    }

    /** BUY / SELL fire only when the signal changes (same as the indicator's markers). */
    fun lastEvents(state: IntArray): Pair<Boolean, Boolean> {
        if (state.isEmpty()) return false to false
        val cur = state.last()
        var prev = 0
        for (i in state.size - 2 downTo 0) if (state[i] != 0) { prev = state[i]; break }
        return (cur == 1 && prev != 1) to (cur == -1 && prev != -1)
    }

    /**
     * For charts: event = 1 where BUY fired, -1 where SELL fired, else 0.
     * regime = the last signal still in force: 1 = HOLD (after a BUY), -1 = stay out (after a SELL), 0 = none yet.
     */
    class Marks(val event: IntArray, val regime: IntArray) {
        /** BUY NOW / SELL NOW on the candle where the signal fired, then HOLD / STAY OUT until it changes. */
        val action: String get() = when {
            event.isEmpty() -> "WAIT"
            event.last() == 1 -> "BUY NOW"
            event.last() == -1 -> "SELL NOW"
            regime.last() == 1 -> "HOLD"
            regime.last() == -1 -> "STAY OUT"
            else -> "WAIT"
        }
    }

    fun marks(state: IntArray): Marks {
        val ev = IntArray(state.size); val reg = IntArray(state.size)
        var last = 0
        for (i in state.indices) {
            val s = state[i]
            ev[i] = if (s == 1 && last != 1) 1 else if (s == -1 && last != -1) -1 else 0
            if (s != 0) last = s
            reg[i] = last
        }
        return Marks(ev, reg)
    }

    fun snapshot(symbol: String, c: List<Candle>, r: Rules = Rules(), zone: ZoneId = IST): SignalRow {
        val a = analyze(c, r, true, zone)
        val last = c.last()
        val lastDay = localDate(last.time, zone)
        val prevClose = c.lastOrNull { localDate(it.time, zone) < lastDay }?.close ?: c.first().open
        val st = a.state.last()
        val atr = a.atr.last()
        val risk = r.slMult * atr
        val (b, s) = lastEvents(a.state)
        val action = marks(a.state).action
        val short = st == -1 || action == "STAY OUT"
        // Trade plan: enter a little better than now, then stop-loss and target measured from that entry.
        val entry = if (short) last.close + r.pullbackAtr * atr else last.close - r.pullbackAtr * atr
        return SignalRow(
            symbol = symbol, close = last.close, prevClose = prevClose, signal = st,
            bull = a.bull.last(), bear = a.bear.last(), rsi = a.rsi.last(),
            stop = if (short) entry + risk else entry - risk,
            target = if (short) entry - r.rr * risk else entry + r.rr * risk,
            volSpike = a.volSpike.last(), barTime = last.time, newSignal = b || s, atr = atr,
            action = action, entry = entry,
        )
    }
}
