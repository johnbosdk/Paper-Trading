package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.Commodities
import java.util.concurrent.ConcurrentHashMap

/**
 * Rupee prices for MCX contracts, estimated from global futures × USD/INR × unit conversion × duty premium
 * × your calibration. Also the single place screens get prices from (stocks via Yahoo, commodities via here).
 */
object Prices {
    @Volatile private var usdInrCache = Double.NaN
    @Volatile private var usdInrTime = 0L
    private val usdCache = ConcurrentHashMap<String, Pair<Long, Quote>>()   // Yahoo ticker -> (time, USD quote)

    /** Live USD/INR (refreshed at most once a minute; last known value if offline). */
    fun usdInr(ctx: Context, nowSec: Long): Double {
        if (!usdInrCache.isNaN() && nowSec - usdInrTime < 60) return usdInrCache
        val v = runCatching { Yahoo.quote("USDINR", nowSec, "5d").ltp }.getOrNull()
        if (v != null && v in 50.0..200.0) {
            usdInrCache = v; usdInrTime = nowSec; Store.setUsdInr(ctx, v)
        } else if (usdInrCache.isNaN()) {
            usdInrCache = Store.usdInr(ctx)
        }
        return usdInrCache
    }

    /** Price data for any symbol: NSE via Yahoo; MCX converted to estimated rupees. */
    fun quote(ctx: Context, symbol: String, nowSec: Long): Quote {
        val c = Commodities.get(symbol) ?: return try {
            Yahoo.quote(symbol, nowSec)
        } catch (e: Exception) {
            // Index Yahoo doesn't carry (e.g. NIFTYFPI): live value from NSE, no candle history.
            if (!com.bws.trader.core.isIndexSymbol(symbol)) throw e
            Quote(symbol, NseFno.indexValue(symbol) ?: throw e, emptyList())
        }
        val cached = usdCache[c.yahoo]
        val usd = if (cached != null && nowSec - cached.first < 30) cached.second
        else Yahoo.quote(symbol, nowSec).also { usdCache[c.yahoo] = nowSec to it }
        val rate = usdInr(ctx, nowSec)
        if (rate.isNaN()) throw IllegalStateException("No USD/INR rate yet")
        val f = Commodities.inrFactor(c, rate, Store.calibration(ctx, c.base))
        return Quote(symbol, usd.ltp * f, Commodities.toInr(usd.candles, f))
    }

    /** Latest price only (commodities in rupees), for the fast on-screen ticker. */
    fun lastPrice(ctx: Context, symbol: String, nowSec: Long): Double {
        val c = Commodities.get(symbol) ?: return Upstox.lastPrices(ctx, listOf(symbol))[symbol]
            ?: Fyers.lastPrices(ctx, listOf(symbol))[symbol] ?: Yahoo.lastPrice(symbol)
        val rate = usdInr(ctx, nowSec)
        if (rate.isNaN()) throw IllegalStateException("No USD/INR rate yet")
        return Yahoo.lastPrice(symbol) * Commodities.inrFactor(c, rate, Store.calibration(ctx, c.base))
    }

    /** Latest prices for many symbols in a few requests (commodities in rupees), for the 1-second watchlist ticker. */
    fun lastPrices(ctx: Context, symbols: List<String>, nowSec: Long): Map<String, Double> {
        // Shares and indices come from Upstox when it's connected, then Fyers for what Upstox missed;
        // commodities and anything neither answered come from Yahoo.
        val upstox = Upstox.lastPrices(ctx, symbols.filterNot { Commodities.isCommodity(it) })
        val fyers = Fyers.lastPrices(ctx, symbols.filter { !Commodities.isCommodity(it) && it !in upstox })
        val raw = Yahoo.lastPrices(symbols.filter { Commodities.isCommodity(it) || (it !in upstox && it !in fyers) }) + upstox + fyers
        val rate = if (symbols.any { Commodities.isCommodity(it) }) runCatching { usdInr(ctx, nowSec) }.getOrDefault(Double.NaN) else Double.NaN
        return raw.mapNotNull { (s, p) ->
            val c = Commodities.get(s) ?: return@mapNotNull s to p
            if (rate.isNaN()) null else s to p * Commodities.inrFactor(c, rate, Store.calibration(ctx, c.base))
        }.toMap()
    }

    /** Chart candles of any timeframe; commodities converted to rupees like [quote]. */
    fun candles(ctx: Context, symbol: String, nowSec: Long, minutes: Int): List<com.bws.trader.core.Candle> {
        // Shares and indices: Upstox when linked, else Yahoo. Commodities stay on Yahoo's world futures.
        val c = Commodities.get(symbol) ?: return Upstox.candles(ctx, symbol, minutes, nowSec) ?: Yahoo.candles(symbol, nowSec, minutes)
        val rate = usdInr(ctx, nowSec)
        if (rate.isNaN()) throw IllegalStateException("No USD/INR rate yet")
        return Commodities.toInr(Yahoo.candles(symbol, nowSec, minutes), Commodities.inrFactor(c, rate, Store.calibration(ctx, c.base)))
    }

    /**
     * Calibrate a commodity's rupee estimate to the MCX price you see at your broker.
     * Applies to the big and mini contracts together (they share one price).
     */
    fun calibrate(ctx: Context, symbol: String, mcxPrice: Double, estimate: Double): String {
        val c = Commodities.get(symbol) ?: return "Not a commodity"
        if (mcxPrice <= 0 || estimate <= 0 || estimate.isNaN()) return "Enter a valid price"
        val ratio = mcxPrice / estimate
        if (ratio !in 0.7..1.3) return "That's more than 30% away from the estimate. Check the unit (${c.unit})."
        Store.setCalibration(ctx, c.base, Store.calibration(ctx, c.base) * ratio)
        Commodities.ALL.filter { it.base == c.base }.forEach { Runner.candleCache.remove(it.symbol) }
        return "${c.name} prices now match MCX (adjusted ${"%+.2f".format((ratio - 1) * 100)}%)"
    }
}
