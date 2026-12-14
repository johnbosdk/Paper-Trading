package com.bws.trader.data

import com.bws.trader.core.Candle
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Price data. ltp = latest traded price; candles = CLOSED 15-minute candles only. */
class Quote(val symbol: String, val ltp: Double, val candles: List<Candle>, val high52: Double = Double.NaN)

/**
 * Yahoo Finance 15-minute candles for NSE stocks (symbol + ".NS").
 * Free and needs no login, but can lag the exchange a little.
 * To use your broker's live feed later, replace this object.
 */
object Yahoo {
    private const val BAR_SEC = 15 * 60

    /** Yahoo ticker for an NSE symbol. Only NIFTY and BANKNIFTY index prices are available from Yahoo. */
    fun ticker(symbol: String) = tickers(symbol).first()

    /** Yahoo tickers to try, in order (some NSE indices are listed under more than one name). */
    fun tickers(symbol: String): List<String> = when (symbol) {
        in com.bws.trader.core.Commodities.ALL.map { it.symbol } -> listOf(com.bws.trader.core.Commodities.get(symbol)!!.yahoo)
        "USDINR" -> listOf("INR=X")
        "NIFTY" -> listOf("^NSEI")
        "BANKNIFTY" -> listOf("^NSEBANK")
        "FINNIFTY" -> listOf("NIFTY_FIN_SERVICE.NS", "^CNXFIN")
        "MIDCPNIFTY" -> listOf("NIFTY_MID_SELECT.NS", "^NSEMDCP50")
        "NIFTYNXT50" -> listOf("^NSMIDCP", "NIFTY_NEXT_50.NS")
        "NIFTYFPI" -> listOf("NIFTY_INDIA_FPI_150.NS", "NIFTY_FPI_150.NS")
        else -> listOf("$symbol.NS")
    }

    /** Try each Yahoo ticker for the symbol until one answers. */
    private fun <T> firstWorking(symbol: String, f: (String) -> T): T {
        var last: Exception? = null
        for (t in tickers(symbol)) {
            try { return f(t) } catch (e: Exception) { last = e }
        }
        throw last ?: IOException("No data for $symbol")
    }

    /** 20 days of 15-min candles (~13 sessions, 300+ candles): enough for the 200-EMA and light on data. */
    fun quote(symbol: String, nowSec: Long, range: String = "20d"): Quote {
        // Fast path for updates every 30-60 s: once the 20 days are loaded, fetch only today's candles
        // (a few KB instead of ~40 KB) and join them onto the saved history.
        val h = hist[symbol]
        if (range == "20d" && h != null && h.size > 200 && nowSec - h.last().time < 6 * 3600) {
            val q = runCatching { firstWorking(symbol) { t -> quoteFor(t, symbol, nowSec, "1d") } }.getOrNull()
            if (q != null) {
                if (q.candles.isEmpty()) return Quote(symbol, q.ltp, h, q.high52)
                val first = q.candles.first().time
                val merged = h.filter { it.time < first } + q.candles
                val kept = if (merged.size > 1400) merged.takeLast(1300) else merged
                hist[symbol] = kept
                return Quote(symbol, q.ltp, kept, q.high52)
            }
        }
        val q = firstWorking(symbol) { t -> quoteFor(t, symbol, nowSec, range) }
        if (range == "20d" && q.candles.size > 200) hist[symbol] = q.candles
        return q
    }

    /** Just the latest price (a ~1 KB request), for the fast on-screen price ticker. */
    fun lastPrice(symbol: String): Double = firstWorking(symbol) { t ->
        val enc = URLEncoder.encode(t, "UTF-8")
        val conn = URL("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=1d&interval=1d").openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for $symbol")
            val meta = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                .getJSONObject("chart").getJSONArray("result").getJSONObject(0).getJSONObject("meta")
            meta.getDouble("regularMarketPrice")
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Latest prices for many symbols at once (20 per request, Yahoo's "spark" endpoint), for the 1-second
     * watchlist ticker. Symbols Yahoo doesn't answer for are simply missing from the result.
     */
    fun lastPrices(symbols: List<String>): Map<String, Double> {
        val out = HashMap<String, Double>()
        for (chunk in symbols.distinct().chunked(20)) {
            val byTicker = chunk.associateBy { ticker(it) }
            val enc = URLEncoder.encode(byTicker.keys.joinToString(","), "UTF-8")
            val conn = URL("https://query1.finance.yahoo.com/v8/finance/spark?symbols=$enc&range=1d&interval=5m")
                .openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            try {
                if (conn.responseCode != 200) continue
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                fun put(t: String, p: Double) { val s = byTicker[t] ?: return; if (!p.isNaN() && p > 0) out[s] = p }
                val spark = root.optJSONObject("spark")
                if (spark != null) {
                    // {"spark":{"result":[{"symbol":"TCS.NS","response":[{"meta":{"regularMarketPrice":...}}]}]}}
                    val arr = spark.optJSONArray("result") ?: continue
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        val meta = r.optJSONArray("response")?.optJSONObject(0)?.optJSONObject("meta") ?: continue
                        put(r.optString("symbol"), meta.optDouble("regularMarketPrice"))
                    }
                } else {
                    // {"TCS.NS":{"close":[...],...}, ...}
                    for (t in root.keys()) {
                        val o = root.optJSONObject(t) ?: continue
                        val closes = o.optJSONArray("close")
                        var last = Double.NaN
                        if (closes != null) for (i in closes.length() - 1 downTo 0) if (!closes.isNull(i)) { last = closes.getDouble(i); break }
                        put(t, if (last.isNaN()) o.optDouble("regularMarketPrice") else last)
                    }
                }
            } catch (_: Exception) {
            } finally {
                conn.disconnect()
            }
        }
        return out
    }

    /** Saved 15-minute history per symbol (raw Yahoo prices), for the fast path above. */
    private val hist = java.util.concurrent.ConcurrentHashMap<String, List<Candle>>()

    /** Finished candles of any chart timeframe (1, 2, 3, 5, 10, 15, 30 or 45 minutes) for the chart. */
    fun candles(symbol: String, nowSec: Long, minutes: Int): List<Candle> {
        if (minutes == 15) return quote(symbol, nowSec).candles
        val (interval, range, join) = com.bws.trader.core.Timeframe.source(minutes)
        val baseSec = (minutes / join) * 60L
        val base = firstWorking(symbol) { t -> quoteFor(t, symbol, nowSec, range, interval, baseSec) }.candles
        return if (join == 1) base else com.bws.trader.core.Timeframe.aggregate(base, minutes, nowSec)
    }

    private fun quoteFor(yTicker: String, symbol: String, nowSec: Long, range: String,
                         interval: String = "15m", barSec: Long = BAR_SEC.toLong()): Quote {
        val enc = URLEncoder.encode(yTicker, "UTF-8")
        val url = URL("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=$range&interval=$interval&includePrePost=false")
        val conn = url.openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for $symbol")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val res = JSONObject(text).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
            val meta = res.optJSONObject("meta")
            val ts = res.optJSONArray("timestamp") ?: return Quote(symbol, meta?.optDouble("regularMarketPrice") ?: Double.NaN, emptyList())
            val q = res.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
            val o = q.getJSONArray("open"); val h = q.getJSONArray("high")
            val l = q.getJSONArray("low"); val c = q.getJSONArray("close"); val v = q.getJSONArray("volume")
            val closed = ArrayList<Candle>(ts.length())
            var lastClose = Double.NaN
            for (i in 0 until ts.length()) {
                if (o.isNull(i) || h.isNull(i) || l.isNull(i) || c.isNull(i)) continue
                val t = ts.getLong(i)
                val candle = Candle(t, o.getDouble(i), h.getDouble(i), l.getDouble(i), c.getDouble(i),
                    if (v.isNull(i)) 0.0 else v.getDouble(i))
                lastClose = candle.close
                if (t + barSec <= nowSec) closed.add(candle)
            }
            val ltp = meta?.optDouble("regularMarketPrice", lastClose) ?: lastClose
            return Quote(symbol, if (ltp.isNaN()) lastClose else ltp, closed, meta?.optDouble("fiftyTwoWeekHigh") ?: Double.NaN)
        } finally {
            conn.disconnect()
        }
    }

    /** Daily candles of COMPLETED days only (today's unfinished day is dropped), ~2 years. Used by swing mode. */
    fun daily(symbol: String, nowSec: Long, range: String = "2y"): List<Candle> =
        firstWorking(symbol) { t -> dailyFor(t, symbol, nowSec, range) }

    private fun dailyFor(yTicker: String, symbol: String, nowSec: Long, range: String): List<Candle> {
        val enc = URLEncoder.encode(yTicker, "UTF-8")
        val url = URL("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=$range&interval=1d&includePrePost=false")
        val conn = url.openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for $symbol")
            val res = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                .getJSONObject("chart").getJSONArray("result").getJSONObject(0)
            val ts = res.optJSONArray("timestamp") ?: return emptyList()
            val q = res.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
            val o = q.getJSONArray("open"); val h = q.getJSONArray("high")
            val l = q.getJSONArray("low"); val c = q.getJSONArray("close"); val v = q.getJSONArray("volume")
            val today = com.bws.trader.core.localDate(nowSec)
            val out = ArrayList<Candle>(ts.length())
            for (i in 0 until ts.length()) {
                if (o.isNull(i) || h.isNull(i) || l.isNull(i) || c.isNull(i)) continue
                val t = ts.getLong(i)
                if (com.bws.trader.core.localDate(t) >= today) continue
                out.add(Candle(t, o.getDouble(i), h.getDouble(i), l.getDouble(i), c.getDouble(i), if (v.isNull(i)) 0.0 else v.getDouble(i)))
            }
            return out
        } finally {
            conn.disconnect()
        }
    }
}
