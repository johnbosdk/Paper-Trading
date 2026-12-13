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
    fun ticker(symbol: String) = when (symbol) {
        in com.bws.trader.core.Commodities.ALL.map { it.symbol } -> com.bws.trader.core.Commodities.get(symbol)!!.yahoo
        "USDINR" -> "INR=X"
        "NIFTY" -> "^NSEI"
        "BANKNIFTY" -> "^NSEBANK"
        else -> "$symbol.NS"
    }

    /** 20 days of 15-min candles (~13 sessions, 300+ candles): enough for the 200-EMA and light on data. */
    fun quote(symbol: String, nowSec: Long, range: String = "20d"): Quote {
        val enc = URLEncoder.encode(ticker(symbol), "UTF-8")
        val url = URL("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=$range&interval=15m&includePrePost=false")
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
                if (t + BAR_SEC <= nowSec) closed.add(candle)
            }
            val ltp = meta?.optDouble("regularMarketPrice", lastClose) ?: lastClose
            return Quote(symbol, if (ltp.isNaN()) lastClose else ltp, closed, meta?.optDouble("fiftyTwoWeekHigh") ?: Double.NaN)
        } finally {
            conn.disconnect()
        }
    }

    /** Daily candles of COMPLETED days only (today's unfinished day is dropped), ~2 years. Used by swing mode. */
    fun daily(symbol: String, nowSec: Long, range: String = "2y"): List<Candle> {
        val enc = URLEncoder.encode(ticker(symbol), "UTF-8")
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
