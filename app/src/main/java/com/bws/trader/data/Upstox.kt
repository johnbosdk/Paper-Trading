package com.bws.trader.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.bws.trader.core.Candle
import com.bws.trader.core.Timeframe
import com.bws.trader.core.isIndexSymbol
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONObject
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * Live prices for NSE shares and indices from Upstox (free with an Upstox account). Only prices are read here:
 * nothing is ordered. You create an app in Upstox's developer console, enter its key, secret and redirect URL in
 * Settings, log in once a day and paste the code Upstox sends back. Whatever Upstox can't answer comes from Yahoo.
 */
object Upstox {
    private const val AUTH_URL = "https://api.upstox.com/v2/login/authorization/dialog"
    private const val TOKEN_URL = "https://api.upstox.com/v2/login/authorization/token"
    private const val LTP_URL = "https://api.upstox.com/v2/market-quote/ltp"
    private const val INSTRUMENTS_URL = "https://assets.upstox.com/market-quote/instruments/exchange/NSE.json.gz"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
    private const val MAX_KEYS = 500              // instrument keys per quote request (Upstox limit)
    private const val MAX_PER_MINUTE = 400        // our own cap, below Upstox's 500 requests a minute
    private const val MAX_PER_HALF_HOUR = 1800    // our own cap, below Upstox's 2,000 requests per 30 minutes
    private const val FRESH_MS = 900L            // a price this young is reused, so two screens share one request
    private const val KEEP_MS = 30_000L          // when a request is skipped or fails, a price this old is still shown
    private const val MAP_MAX_AGE_MS = 20 * 3_600_000L
    private const val RETRY_MAP_MS = 600_000L     // after a failed share-list download, wait 10 minutes
    private const val IST_OFFSET_MS = 19_800_000L
    private const val DAY_MS = 86_400_000L
    private const val CANDLE_URL = "https://api.upstox.com/v3/historical-candle"
    private const val INTRADAY_URL = "https://api.upstox.com/v3/historical-candle/intraday"

    /** App index names that Upstox spells differently. */
    private val INDEX_ALIAS = mapOf("NIFTY" to "NIFTY50", "BANKNIFTY" to "NIFTYBANK", "FINNIFTY" to "NIFTYFINSERVICE")

    private val prices = ConcurrentHashMap<String, Pair<Long, Double>>()   // app symbol -> (time ms, price)
    private val sent = ArrayDeque<Long>()                                   // when each request went out (ms)
    @Volatile private var instruments: Map<String, String> = emptyMap()     // "EQ:SYMBOL" or "IDX:NAME" -> instrument key
    @Volatile private var lastDownloadTry = 0L
    @Volatile private var lastError = ""                                    // what Upstox last answered, if not OK

    /** The Upstox login page for your app. Open it, log in, then paste the code Upstox sends back into Settings. */
    fun loginUrl(ctx: Context): String =
        "$AUTH_URL?response_type=code&client_id=${enc(Store.upstoxKey(ctx))}&redirect_uri=${enc(Store.upstoxRedirect(ctx))}"

    /** True while there is a usable token: the analytics token, or a daily login that hasn't ended. */
    fun connected(ctx: Context): Boolean = tokenFor(ctx).isNotEmpty()

    /** The token to send: the analytics token if one is saved, else today's login (empty once that has ended). */
    fun tokenFor(ctx: Context): String {
        val analytics = Store.upstoxAnalytics(ctx)
        if (analytics.isNotBlank()) return analytics
        val daily = Store.upstoxToken(ctx)
        return if (daily.isNotBlank() && System.currentTimeMillis() < tokenEnd(Store.upstoxTokenTime(ctx))) daily else ""
    }

    /** Saves the analytics token (blank removes it) and checks it with one price. Returns "" when it works. */
    fun saveAnalytics(ctx: Context, token: String): String {
        val t = token.trim()
        Store.setUpstoxAnalytics(ctx, t)
        prices.clear()
        lastError = ""
        if (t.isEmpty()) return "Analytics token removed."
        val got = runCatching { fetch(ctx, listOf("NIFTY")) }.getOrDefault(emptyMap())
        return if (got.isNotEmpty()) "" else "Saved, but Upstox didn't return a price: ${lastError.ifEmpty { "no price came back" }}"
    }

    /** A login ends at the first 3:30 AM (Indian time) after it was issued. */
    fun tokenEnd(issued: Long): Long {
        val day = (issued + IST_OFFSET_MS) / DAY_MS
        val at = day * DAY_MS + 12_600_000L - IST_OFFSET_MS
        return if (at > issued) at else at + DAY_MS
    }

    /** One line for the Settings screen. */
    fun status(ctx: Context): String {
        val state = when {
            Store.upstoxAnalytics(ctx).isNotBlank() -> "Connected with your analytics token (valid one year). No daily login. Every stock in your lists updates about every second."
            Store.upstoxToken(ctx).isBlank() -> "Not connected. Prices come from Yahoo."
            connected(ctx) -> "Connected. Every stock in your lists updates about every second. Upstox prices are on until ${istTime(tokenEnd(Store.upstoxTokenTime(ctx)))}."
            else -> "Login ended. Log in again for Upstox prices (Yahoo is used meanwhile)."
        }
        return if (lastError.isEmpty()) state else "$state Last error: $lastError"
    }

    /** Trades the code from the login page for an access token. Returns "" when connected, otherwise what went wrong. */
    fun connect(ctx: Context, pasted: String): String {
        val code = pasted.trim().let { if (it.contains("code=")) it.substringAfter("code=").substringBefore("&") else it }.trim()
        if (code.isEmpty()) return "Paste the code from the Upstox page first."
        if (Store.upstoxKey(ctx).isEmpty() || Store.upstoxSecret(ctx).isEmpty()) return "Enter the API key and secret first."
        return try {
            val form = "code=${enc(code)}&client_id=${enc(Store.upstoxKey(ctx))}&client_secret=${enc(Store.upstoxSecret(ctx))}" +
                "&redirect_uri=${enc(Store.upstoxRedirect(ctx))}&grant_type=authorization_code"
            val (status, text) = send(open(TOKEN_URL, "POST", form))
            val token = if (status == 200) runCatching { JSONObject(text).optString("access_token") }.getOrDefault("") else ""
            if (token.isEmpty()) {
                "Upstox said no ($status): ${errorText(text)}"
            } else {
                Store.setUpstoxToken(ctx, token, System.currentTimeMillis())
                instrumentMap(ctx)   // load the share list now, so the first prices come quickly
                ""
            }
        } catch (e: Exception) {
            "Couldn't reach Upstox: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun disconnect(ctx: Context) {
        Store.setUpstoxToken(ctx, "", 0L)
        Store.setUpstoxAnalytics(ctx, "")
        lastError = ""
        prices.clear()
    }

    /**
     * Latest prices for NSE shares and indices. Symbols Upstox can't answer are left out, so the caller uses Yahoo
     * for them. Returns nothing when not connected. Never throws.
     */
    fun lastPrices(ctx: Context, symbols: List<String>): Map<String, Double> {
        if (!connected(ctx)) return emptyMap()
        return runCatching { fetch(ctx, symbols) }.getOrDefault(emptyMap())
    }

    private fun fetch(ctx: Context, symbols: List<String>): Map<String, Double> {
        val now = System.currentTimeMillis()
        val out = HashMap<String, Double>()
        val map = instrumentMap(ctx)
        if (map.isEmpty()) return out
        val wanted = HashMap<String, String>()     // instrument key -> app symbol
        val labels = HashMap<String, String>()     // "NSE_EQ:SYMBOL" (how Upstox labels a share) -> app symbol
        for (s in symbols.distinct()) {
            val hit = prices[s]
            if (hit != null && now - hit.first < FRESH_MS) {
                out[s] = hit.second
                continue
            }
            val key = instrumentKey(map, s) ?: continue
            wanted[key] = s
            if (!isIndexSymbol(s)) labels["NSE_EQ:$s"] = s
        }
        for (chunk in wanted.keys.toList().chunked(MAX_KEYS)) {
            if (!allowRequest()) break
            val list = chunk.joinToString(",") { enc(it).replace("+", "%20") }
            val (code, text) = send(open("$LTP_URL?instrument_key=$list", token = tokenFor(ctx)))
            if (code != 200) {
                lastError = "Upstox answered HTTP $code: ${errorText(text)}"
                if (code == 401 && Store.upstoxAnalytics(ctx).isEmpty()) {
                    Store.setUpstoxToken(ctx, "", 0L)   // login ended early: fall back to Yahoo until the next login
                }
                break
            }
            lastError = ""
            val data = JSONObject(text).optJSONObject("data") ?: break
            val names = data.keys()
            while (names.hasNext()) {
                val label = names.next()
                val item = data.optJSONObject(label) ?: continue
                val price = item.optDouble("last_price", Double.NaN)
                if (price.isNaN() || price <= 0) continue
                val sym = wanted[item.optString("instrument_token")] ?: wanted[label] ?: labels[label] ?: continue
                out[sym] = price
                prices[sym] = now to price
            }
        }
        // Shares skipped by the request limit, or left out by a failed request, keep their last Upstox price briefly,
        // instead of dropping to Yahoo's delayed prices for a moment.
        for (sym in wanted.values) {
            if (sym in out) continue
            prices[sym]?.takeIf { now - it.first < KEEP_MS }?.let { out[sym] = it.second }
        }
        return out
    }

    /** Keeps us under Upstox's request limits. False means skip Upstox this time; Yahoo answers instead. */
    @Synchronized private fun allowRequest(): Boolean {
        val now = System.currentTimeMillis()
        while (sent.isNotEmpty() && now - sent.first() > 1_800_000L) sent.removeFirst()
        if (sent.size >= MAX_PER_HALF_HOUR || sent.count { now - it < 60_000L } >= MAX_PER_MINUTE) return false
        sent.addLast(now)
        return true
    }

    /** Share and index names mapped to Upstox instrument keys. Downloaded at most every 20 hours, then kept on the phone. */
    @Synchronized private fun instrumentMap(ctx: Context): Map<String, String> {
        if (instruments.isNotEmpty()) return instruments
        val now = System.currentTimeMillis()
        val saved = Store.upstoxMap(ctx)
        if (saved.isNotEmpty()) {
            instruments = runCatching { parseMap(saved) }.getOrDefault(emptyMap())
            if (instruments.isNotEmpty() && now - Store.upstoxMapTime(ctx) < MAP_MAX_AGE_MS) return instruments
        }
        if (now - lastDownloadTry < RETRY_MAP_MS) return instruments
        lastDownloadTry = now
        val fresh = runCatching { download() }.getOrNull()
        if (fresh != null && fresh.isNotEmpty()) {
            instruments = fresh
            val j = JSONObject()
            for ((k, v) in fresh) j.put(k, v)
            Store.setUpstoxMap(ctx, j.toString(), now)
        }
        return instruments
    }

    private fun parseMap(json: String): Map<String, String> {
        val j = JSONObject(json)
        val out = HashMap<String, String>()
        val keys = j.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = j.getString(k)
        }
        return out
    }

    /** Streams Upstox's NSE instrument file (gzipped JSON), keeping only the NSE shares and indices. */
    private fun download(): Map<String, String> {
        val conn = URL(INSTRUMENTS_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", UA)
        val out = HashMap<String, String>()
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for the Upstox share list")
            GZIPInputStream(conn.inputStream).use { gz ->
                JsonReader(InputStreamReader(gz, Charsets.UTF_8)).use { r ->
                    r.beginArray()
                    while (r.hasNext()) {
                        var key = ""
                        var symbol = ""
                        var name = ""
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "instrument_key" -> key = r.text()
                                "trading_symbol" -> symbol = r.text()
                                "name" -> name = r.text()
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        if (key.startsWith("NSE_EQ|") && symbol.isNotEmpty()) {
                            out["EQ:$symbol"] = key
                        } else if (key.startsWith("NSE_INDEX|")) {
                            out["IDX:${norm(key.removePrefix("NSE_INDEX|"))}"] = key
                            if (symbol.isNotEmpty()) out["IDX:${norm(symbol)}"] = key
                            if (name.isNotEmpty()) out["IDX:${norm(name)}"] = key
                        }
                    }
                    r.endArray()
                }
            }
        } finally {
            conn.disconnect()
        }
        return out
    }

    private fun instrumentKey(map: Map<String, String>, symbol: String): String? =
        if (isIndexSymbol(symbol)) {
            listOfNotNull(INDEX_ALIAS[symbol], symbol).map { map["IDX:${norm(it)}"] }.firstOrNull { it != null }
        } else {
            map["EQ:$symbol"]
        }

    /**
     * Chart candles for an NSE share or index, oldest first, closed bars only. Null when Upstox can't answer, so the
     * caller uses Yahoo. The 3, 10 and 45 minute charts are built from a base interval, as Yahoo's path does.
     */
    fun candles(ctx: Context, symbol: String, minutes: Int, nowSec: Long): List<Candle>? {
        if (!connected(ctx)) return null
        val key = instrumentKey(instrumentMap(ctx), symbol) ?: return null
        val base = when (minutes) {
            3 -> 1
            10 -> 5
            45 -> 15
            else -> minutes
        }
        val list = runCatching { fetchCandles(ctx, key, base, nowSec) }.getOrNull() ?: return null
        return if (base == minutes) list else Timeframe.aggregate(list, minutes, nowSec)
    }

    /** Earlier days in one request, then today's bars from the intraday endpoint, so today's chart is complete. */
    private fun fetchCandles(ctx: Context, key: String, base: Int, nowSec: Long): List<Candle>? {
        val today = Instant.ofEpochSecond(nowSec).atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()
        val k = enc(key).replace("+", "%20")
        val days = when {            // Upstox caps one request at a month for 1–15 minute bars, and at a quarter above that
            base <= 1 -> 5L
            base <= 5 -> 15L
            else -> 30L
        }
        val history = "$CANDLE_URL/$k/minutes/$base/${today.minusDays(1)}/${today.minusDays(days)}"
        val intraday = "$INTRADAY_URL/$k/minutes/$base"
        val out = HashMap<Long, Candle>()
        var failed = false
        for (url in listOf(history, intraday)) {
            if (!allowRequest()) { failed = true; break }
            val (code, text) = send(open(url, token = tokenFor(ctx)))
            if (code != 200) {
                lastError = "Upstox answered HTTP $code: ${errorText(text)}"
                failed = true
                continue
            }
            val rows = JSONObject(text).optJSONObject("data")?.optJSONArray("candles") ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONArray(i) ?: continue
                val t = epochSeconds(row.get(0)) ?: continue
                val o = row.optDouble(1)
                val h = row.optDouble(2)
                val l = row.optDouble(3)
                val c = row.optDouble(4)
                if (o.isNaN() || h.isNaN() || l.isNaN() || c.isNaN() || c <= 0) continue
                if (t + base * 60L > nowSec) continue   // still forming: closed bars only, as Yahoo's
                val v = row.optDouble(5, 0.0)
                out[t] = Candle(t, o, h, l, c, if (v.isNaN()) 0.0 else v)
            }
        }
        if (out.isEmpty()) return null           // nothing usable: the caller falls back to Yahoo
        if (!failed) lastError = ""
        return out.values.sortedBy { it.time }
    }

    /** Upstox gives candle times as ISO text with an offset, or as a number (seconds or milliseconds). */
    private fun epochSeconds(raw: Any?): Long? = when (raw) {
        is Number -> raw.toLong().let { if (it > 100_000_000_000L) it / 1000 else it }
        is String -> runCatching { OffsetDateTime.parse(raw).toEpochSecond() }.getOrNull()
        else -> null
    }

    private fun norm(s: String): String = s.uppercase().filter { it.isLetterOrDigit() }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun istTime(ms: Long): String =
        SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH)
            .apply { timeZone = TimeZone.getTimeZone("Asia/Kolkata") }
            .format(java.util.Date(ms))

    private fun open(url: String, method: String = "GET", form: String? = null, token: String? = null): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", UA)
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        if (form != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
        }
        return conn
    }

    /** Status code and body. Reads the error body too, so a refused login says why. */
    private fun send(conn: HttpURLConnection): Pair<Int, String> = try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
    } finally {
        conn.disconnect()
    }

    private fun errorText(text: String): String = runCatching {
        val j = JSONObject(text)
        j.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.takeIf { it.isNotBlank() }
            ?: j.optString("message").takeIf { it.isNotBlank() }
            ?: text.take(160)
    }.getOrDefault(text.take(160))
}

/** A JSON string, or "" for null. */
private fun JsonReader.text(): String =
    if (peek() == JsonToken.NULL) {
        nextNull()
        ""
    } else {
        nextString()
    }
