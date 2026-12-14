package com.bws.trader.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** One strike of the option chain (previous trading day, from NSE). */
data class ChainRow(val strike: Double, val ceSettle: Double, val ceOi: Long, val peSettle: Double, val peOi: Long)

/** One F&O underlying (stock or index) from the NSE F&O bhavcopy. Dates are ISO yyyy-MM-dd. */
data class FnoUnderlying(
    val symbol: String,
    val isIndex: Boolean,
    val lotSize: Int,
    val futExpiries: List<String>,
    val optExpiries: List<String>,
    val underlyingPx: Double,
    val chain: List<ChainRow>,          // nearest option expiry only
    val isCommodity: Boolean = false,   // MCX contract (prices estimated in rupees)
)

data class FnoData(val asOf: String, val items: Map<String, FnoUnderlying>)

/** What a position is: shares, a future, or a bought option. */
data class Contract(
    val product: String = "EQ",         // EQ, FUT, OPT
    val lotSize: Int = 1,
    val optType: String = "",           // CE or PE
    val strike: Double = 0.0,
    val expiry: String = "",            // ISO date
    val sigma: Double = 0.0,            // annual volatility used for option estimates
)

object Pricing {
    const val RATE = 0.065              // risk-free rate used for estimates

    private fun normCdf(x: Double): Double {
        // Abramowitz-Stegun 7.1.26 via erf, accurate to ~1e-7
        val t = 1.0 / (1.0 + 0.3275911 * abs(x) / sqrt(2.0))
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t *
            exp(-x * x / 2)
        return if (x >= 0) 0.5 * (1 + y) else 0.5 * (1 - y)
    }

    /** Black-Scholes premium. t in years. */
    fun blackScholes(spot: Double, strike: Double, t: Double, sigma: Double, call: Boolean, r: Double = RATE): Double {
        if (spot <= 0 || strike <= 0) return 0.0
        if (t <= 0 || sigma <= 0) return max(0.0, if (call) spot - strike else strike - spot)
        val d1 = (ln(spot / strike) + (r + sigma * sigma / 2) * t) / (sigma * sqrt(t))
        val d2 = d1 - sigma * sqrt(t)
        return if (call) spot * normCdf(d1) - strike * exp(-r * t) * normCdf(d2)
        else strike * exp(-r * t) * normCdf(-d2) - spot * normCdf(-d1)
    }

    /** Years until expiry (3:30 PM IST), at least 15 minutes. */
    fun yearsToExpiry(expiryIso: String, nowSec: Long): Double {
        val exp = LocalDate.parse(expiryIso).atTime(LocalTime.of(15, 30)).atZone(IST).toEpochSecond()
        return max((exp - nowSec).toDouble(), 900.0) / (365.0 * 86400)
    }

    fun optionPrice(c: Contract, spot: Double, nowSec: Long): Double =
        round05(blackScholes(spot, c.strike, yearsToExpiry(c.expiry, nowSec), c.sigma, c.optType == "CE"))

    /** Annualised volatility from 15-minute closes (25 candles a day). */
    fun historicalVol(c: List<Candle>, bars: Int = 500, barsPerDay: Double = 25.0): Double {
        val closes = c.takeLast(bars + 1).map { it.close }
        if (closes.size < 30) return 0.25
        val r = closes.zipWithNext { a, b -> ln(b / a) }
        val mean = r.average()
        val sd = sqrt(r.sumOf { (it - mean) * (it - mean) } / (r.size - 1))
        return (sd * sqrt(barsPerDay * 252)).coerceIn(0.08, 1.5)
    }

    /** Commodities trade ~23 hours on global markets (~92 fifteen-minute candles a day). */
    fun historicalVolFor(symbol: String, c: List<Candle>) =
        historicalVol(c, barsPerDay = if (Commodities.isCommodity(symbol)) 92.0 else 25.0)

    fun round05(x: Double) = (x * 20).roundToLong() / 20.0

    fun strikeStep(symbol: String, price: Double) = when {
        symbol == "NIFTY" -> 50.0
        symbol == "BANKNIFTY" -> 100.0
        price < 250 -> 2.5
        price < 500 -> 5.0
        price < 1000 -> 10.0
        price < 2500 -> 20.0
        price < 5000 -> 50.0
        else -> 100.0
    }

    /** Strike nearest to spot: from NSE's strike list when available, otherwise a standard step. */
    fun atmStrike(u: FnoUnderlying?, symbol: String, spot: Double): Double {
        val strikes = u?.chain?.map { it.strike }.orEmpty()
        if (strikes.isNotEmpty()) return strikes.minBy { abs(it - spot) }
        val step = strikeStep(symbol, spot)
        return Math.round(spot / step) * step
    }

    /** Nearest expiry that isn't today (avoids expiry-day contracts). */
    fun nextExpiry(expiries: List<String>, today: LocalDate): String? =
        expiries.map { LocalDate.parse(it) }.filter { it.isAfter(today) }.minOrNull()?.toString()
}

/** Reads NSE's F&O bhavcopy CSV (UDiFF format: BhavCopy_NSE_FO_0_0_0_YYYYMMDD_F_0000.csv). */
object FnoParser {
    private val dmy: DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive()
        .appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH)

    private fun isoDate(s: String): String? {
        val t = s.trim()
        if (t.isEmpty() || t == "-") return null
        return runCatching { LocalDate.parse(t.take(10)).toString() }.getOrNull()
            ?: runCatching { LocalDate.parse(t, dmy).toString() }.getOrNull()
    }

    private fun split(line: String): List<String> {
        if ('"' !in line) return line.split(',')
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false
        for (ch in line) when {
            ch == '"' -> q = !q
            ch == ',' && !q -> { out.add(sb.toString()); sb.setLength(0) }
            else -> sb.append(ch)
        }
        out.add(sb.toString())
        return out
    }

    private class OptRow(val expiry: String, val strike: Double, val type: String, val settle: Double, val oi: Long, val und: Double)

    fun parse(csv: String): FnoData {
        val lines = csv.lineSequence().filter { it.isNotBlank() }.iterator()
        require(lines.hasNext()) { "Empty F&O file" }
        val header = split(lines.next()).map { it.trim() }
        fun col(name: String) = header.indexOf(name).also { require(it >= 0) { "Column $name missing in F&O file" } }
        val cTp = col("FinInstrmTp"); val cSym = col("TckrSymb"); val cExp = col("XpryDt")
        val cStrike = col("StrkPric"); val cOpt = col("OptnTp"); val cSettle = col("SttlmPric")
        val cOi = col("OpnIntrst"); val cLot = col("NewBrdLotQty"); val cUnd = col("UndrlygPric")
        val cDate = header.indexOf("TradDt")

        val lot = HashMap<String, Int>(); val isIndex = HashMap<String, Boolean>()
        val futExp = HashMap<String, MutableSet<String>>(); val optExp = HashMap<String, MutableSet<String>>()
        val opts = HashMap<String, MutableList<OptRow>>(); val und = HashMap<String, Double>()
        var asOf = ""
        while (lines.hasNext()) {
            val f = split(lines.next())
            if (f.size <= maxOf(cTp, cSym, cExp, cStrike, cOpt, cSettle, cOi, cLot, cUnd)) continue
            val tp = f[cTp].trim()
            val sym = f[cSym].trim()
            val exp = isoDate(f[cExp]) ?: continue
            if (asOf.isEmpty() && cDate >= 0) asOf = isoDate(f[cDate]) ?: ""
            when (tp) {
                "STF", "IDF" -> {
                    futExp.getOrPut(sym) { sortedSetOf() }.add(exp)
                    f[cLot].trim().toDoubleOrNull()?.toInt()?.let { if (it > 0) lot[sym] = it }
                    isIndex[sym] = tp == "IDF"
                    f[cUnd].trim().toDoubleOrNull()?.let { if (it > 0) und[sym] = it }
                }
                "STO", "IDO" -> {
                    optExp.getOrPut(sym) { sortedSetOf() }.add(exp)
                    val strike = f[cStrike].trim().toDoubleOrNull() ?: continue
                    opts.getOrPut(sym) { ArrayList() }.add(
                        OptRow(exp, strike, f[cOpt].trim().uppercase(), f[cSettle].trim().toDoubleOrNull() ?: 0.0,
                            f[cOi].trim().toDoubleOrNull()?.toLong() ?: 0L, f[cUnd].trim().toDoubleOrNull() ?: 0.0),
                    )
                    if (sym !in lot) f[cLot].trim().toDoubleOrNull()?.toInt()?.let { if (it > 0) lot[sym] = it }
                    isIndex.putIfAbsent(sym, tp == "IDO")
                }
            }
        }
        val items = HashMap<String, FnoUnderlying>()
        for (sym in lot.keys) {
            val oExp = optExp[sym]?.toList().orEmpty()
            val nearest = oExp.firstOrNull()
            val rows = opts[sym].orEmpty().filter { it.expiry == nearest }
            val px = und[sym] ?: rows.firstOrNull { it.und > 0 }?.und ?: 0.0
            val chain = rows.groupBy { it.strike }.map { (k, g) ->
                val ce = g.firstOrNull { it.type == "CE" }; val pe = g.firstOrNull { it.type == "PE" }
                ChainRow(k, ce?.settle ?: 0.0, ce?.oi ?: 0L, pe?.settle ?: 0.0, pe?.oi ?: 0L)
            }.filter { px <= 0 || abs(it.strike / px - 1) <= 0.2 }
                .sortedBy { if (px > 0) abs(it.strike - px) else it.strike }.take(60).sortedBy { it.strike }
            items[sym] = FnoUnderlying(sym, isIndex[sym] == true, lot.getValue(sym),
                futExp[sym]?.toList().orEmpty(), oExp.take(3), px, chain)
        }
        return FnoData(asOf, items)
    }
}

private val INDEX_SYMBOLS = setOf("NIFTY", "BANKNIFTY", "FINNIFTY", "MIDCPNIFTY", "NIFTYNXT50", "NIFTYFPI")
fun isIndexSymbol(s: String) = s in INDEX_SYMBOLS

/** Picks the contract to trade for a view on a symbol. */
object ContractPicker {
    /** Product for automatic trades: F&O mode applies to F&O names only; indices can't be bought as shares. */
    fun autoProduct(u: FnoUnderlying?, symbol: String, mode: String): String = when {
        u == null -> if (isIndexSymbol(symbol) || Commodities.isCommodity(symbol)) "NONE" else "EQ"
        mode == "EQ" && (u.isIndex || u.isCommodity) -> "FUT"
        else -> mode
    }

    fun pick(
        u: FnoUnderlying?, symbol: String, product: String, spotSide: String, spot: Double, sigma: Double, today: LocalDate,
    ): Contract? = when (product) {
        "EQ" -> if (u?.isIndex == true || u?.isCommodity == true || isIndexSymbol(symbol) || Commodities.isCommodity(symbol)) null else Contract()
        "FUT" -> u?.let { x -> Pricing.nextExpiry(x.futExpiries, today)?.let { Contract("FUT", x.lotSize, expiry = it) } }
        "OPT" -> u?.let { x ->
            Pricing.nextExpiry(x.optExpiries, today)?.let { exp ->
                Contract("OPT", x.lotSize, if (spotSide == "LONG") "CE" else "PE", Pricing.atmStrike(x, symbol, spot), exp, sigma)
            }
        }
        else -> null
    }
}
