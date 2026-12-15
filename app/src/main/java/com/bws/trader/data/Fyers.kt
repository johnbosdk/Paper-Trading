package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.isIndexSymbol
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Fyers live prices for NSE shares and indices, used as a backup to Upstox: the app asks Fyers only for the symbols
 * Upstox didn't answer. Prices only; no orders. Each person uses their own Fyers app and login.
 */
object Fyers {
    private const val AUTH_URL = "https://api-t1.fyers.in/api/v3/generate-authcode"
    private const val VALIDATE_URL = "https://api-t1.fyers.in/api/v3/validate-authcode"
    private const val REFRESH_URL = "https://api-t1.fyers.in/api/v3/validate-refresh-token"
    private const val QUOTES_URL = "https://api-t1.fyers.in/data/quotes"
    private const val REFRESH_MS = 15 * 86_400_000L   // the refresh token lasts about 15 days from when it was issued
    private const val BATCH = 50              // Quotes API: 50 symbols per request on the Standard plan
    private const val GAP_MS = 5_000L         // at least 5 s between requests, so the app stays well under 50 a minute
    private const val DAY_CAP = 4_000         // Standard allows 5,000 data requests a day; keep a margin
    private const val FRESH_MS = 5_500L       // a price this young is reused: longer than the gap, so Yahoo isn't used between requests
    private const val KEEP_MS = 30_000L       // when a request is skipped or fails, a price this old is still shown
    private const val IST_OFFSET_MS = 19_800_000L
    private const val DAY_MS = 86_400_000L
    private const val SIX_THIRTY_MS = 23_400_000L   // 6:30 AM, as an offset from Indian midnight

    /** App symbol -> Fyers index name. Indices not listed here are left to Yahoo. */
    private val INDEX_NAMES = mapOf(
        "NIFTY" to "NIFTY50-INDEX", "BANKNIFTY" to "NIFTYBANK-INDEX", "FINNIFTY" to "FINNIFTY-INDEX",
        "MIDCPNIFTY" to "MIDCPNIFTY-INDEX", "NIFTYNXT50" to "NIFTYNXT50-INDEX",
    )

    private val prices = ConcurrentHashMap<String, Pair<Long, Double>>()   // app symbol -> (time ms, price)
    @Volatile private var lastError = ""
    private var lastRequest = 0L
    private var dayNumber = -1L
    private var dayCount = 0

    /** The Fyers login page. The app ID and redirect URL must match the Fyers app exactly. */
    fun loginUrl(ctx: Context): String =
        "$AUTH_URL?client_id=${enc(Store.fyersAppId(ctx))}&redirect_uri=${enc(Store.fyersRedirect(ctx))}&response_type=code&state=bws"

    /** True while today's login is still valid. Fyers logins end at 6:30 AM Indian time. */
    fun connected(ctx: Context): Boolean {
        val token = Store.fyersToken(ctx)
        return token.isNotBlank() && System.currentTimeMillis() < tokenEnd(Store.fyersTokenTime(ctx))
    }

    /** A login ends at the first 6:30 AM (Indian time) after it was issued. */
    fun tokenEnd(issued: Long): Long {
        val day = (issued + IST_OFFSET_MS) / DAY_MS
        val at = day * DAY_MS + SIX_THIRTY_MS - IST_OFFSET_MS
        return if (at > issued) at else at + DAY_MS
    }

    /** True when the refresh token is still valid, so today's login can be renewed with the PIN. */
    fun canRenew(ctx: Context): Boolean =
        Store.fyersRefresh(ctx).isNotBlank() && System.currentTimeMillis() < Store.fyersRefreshTime(ctx) + REFRESH_MS

    /** One line for the Settings screen. */
    fun status(ctx: Context): String {
        val state = when {
            connected(ctx) -> "Connected. Fyers updates up to 50 stocks about every 6 seconds: Fyers allows 5,000 data requests a day, so it can't match Upstox's speed. Fyers fills in when Upstox can't answer, until ${istTime(tokenEnd(Store.fyersTokenTime(ctx)))}."
            canRenew(ctx) -> "Login ended. Enter your Fyers PIN to renew it for today, or log in again in the browser."
            Store.fyersToken(ctx).isBlank() -> "Not connected. Prices come from Upstox, then Yahoo."
            else -> "Login ended. Log in again for Fyers prices."
        }
        return if (lastError.isEmpty()) state else "$state Last error: $lastError"
    }

    /** Trades the code from the login page for an access token. Returns "" when connected, otherwise what went wrong. */
    fun connect(ctx: Context, pasted: String): String {
        val code = pasted.trim().let { if (it.contains("auth_code=")) it.substringAfter("auth_code=").substringBefore("&") else it }.trim()
        if (code.isEmpty()) return "Paste the code or the whole address first."
        val id = Store.fyersAppId(ctx)
        val secret = Store.fyersSecret(ctx)
        if (id.isEmpty() || secret.isEmpty()) return "Enter the app ID and secret first."
        return try {
            val body = JSONObject()
                .put("grant_type", "authorization_code")
                .put("appIdHash", sha256("$id:$secret"))
                .put("code", code)
                .toString()
            val (status, text) = send(open(VALIDATE_URL, "POST", body, auth = null))
            val json = runCatching { JSONObject(text) }.getOrNull()
            val token = json?.optString("access_token").orEmpty()
            if (status == 200 && token.isNotEmpty()) {
                val now = System.currentTimeMillis()
                Store.setFyersToken(ctx, token, now)
                Store.setFyersRefresh(ctx, json?.optString("refresh_token").orEmpty(), now)
                lastError = ""
                prices.clear()
                ""
            } else {
                val reason = json?.optString("message").orEmpty().ifEmpty { text.take(160) }
                "Fyers said no ($status): $reason"
            }
        } catch (e: Exception) {
            "Couldn't reach Fyers: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /**
     * Renews today's login with the refresh token and your Fyers PIN, so the browser login isn't needed for about 15 days.
     * The PIN is used once for this request and never saved. Returns "" when connected, otherwise what went wrong.
     */
    fun renew(ctx: Context, pin: String): String {
        if (!canRenew(ctx)) return "The refresh token has run out. Log in again in the browser."
        if (pin.isBlank()) return "Enter your Fyers PIN first."
        val id = Store.fyersAppId(ctx)
        val secret = Store.fyersSecret(ctx)
        if (id.isEmpty() || secret.isEmpty()) return "Enter the app ID and secret first."
        return try {
            val body = JSONObject()
                .put("grant_type", "refresh_token")
                .put("appIdHash", sha256("$id:$secret"))
                .put("refresh_token", Store.fyersRefresh(ctx))
                .put("pin", pin)
                .toString()
            val (status, text) = send(open(REFRESH_URL, "POST", body, auth = null))
            val json = runCatching { JSONObject(text) }.getOrNull()
            val token = json?.optString("access_token").orEmpty()
            if (status == 200 && token.isNotEmpty()) {
                val now = System.currentTimeMillis()
                Store.setFyersToken(ctx, token, now)
                json?.optString("refresh_token").orEmpty().takeIf { it.isNotEmpty() }?.let { Store.setFyersRefresh(ctx, it, now) }
                lastError = ""
                prices.clear()
                ""
            } else {
                val reason = json?.optString("message").orEmpty().ifEmpty { text.take(160) }
                "Fyers said no ($status): $reason"
            }
        } catch (e: Exception) {
            "Couldn't reach Fyers: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun disconnect(ctx: Context) {
        Store.setFyersToken(ctx, "", 0L)
        Store.setFyersRefresh(ctx, "", 0L)
        lastError = ""
        prices.clear()
    }

    /**
     * Latest prices for NSE shares and indices. Symbols Fyers can't answer are left out, so the caller uses Yahoo.
     * Returns nothing when not connected. Never throws.
     */
    fun lastPrices(ctx: Context, symbols: List<String>): Map<String, Double> {
        if (!connected(ctx)) return emptyMap()
        return runCatching { fetch(ctx, symbols) }.getOrDefault(emptyMap())
    }

    private fun fetch(ctx: Context, symbols: List<String>): Map<String, Double> {
        val now = System.currentTimeMillis()
        val out = HashMap<String, Double>()
        val want = LinkedHashMap<String, String>()          // Fyers name -> app symbol
        for (s in symbols) {
            val hit = prices[s]
            if (hit != null && now - hit.first < FRESH_MS) {
                out[s] = hit.second
            } else {
                val name = fyersName(s)
                if (name != null) want[name] = s
            }
        }
        var ok = true
        for (chunk in want.keys.chunked(BATCH)) {
            if (!allowRequest()) { ok = false; break }
            val list = chunk.joinToString(",") { enc(it).replace("%3A", ":") }
            val auth = "${Store.fyersAppId(ctx)}:${Store.fyersToken(ctx)}"
            val (status, text) = send(open("$QUOTES_URL?symbols=$list", "GET", null, auth = auth))
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (status != 200 || json == null || json.optString("s") != "ok") {
                lastError = "Fyers answered $status: ${json?.optString("message").orEmpty()}"
                if (status == 401 || json?.optInt("code") == -16) Store.setFyersToken(ctx, "", 0L)   // login rejected
                ok = false
                break
            }
            val rows = json.optJSONArray("d") ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val app = want[row.optString("n")] ?: continue
                val lp = row.optJSONObject("v")?.optDouble("lp", Double.NaN) ?: Double.NaN
                if (lp.isNaN() || lp <= 0) continue
                out[app] = lp
                prices[app] = now to lp
            }
        }
        // Shares skipped by the 5-second gap, or left out by a failed request, keep their last Fyers price briefly,
        // instead of dropping to Yahoo's delayed 5-minute prices between two Fyers requests.
        for (app in want.values) {
            if (app in out) continue
            prices[app]?.takeIf { now - it.first < KEEP_MS }?.let { out[app] = it.second }
        }
        if (ok) lastError = ""
        return out
    }

    /** Fyers's name for an app symbol, or null when there's no name for it here. */
    private fun fyersName(symbol: String): String? =
        if (isIndexSymbol(symbol)) INDEX_NAMES[symbol]?.let { "NSE:$it" } else "NSE:$symbol-EQ"

    /**
     * Keeps requests within the Standard plan's limits: at least [GAP_MS] apart, and at most [DAY_CAP] a day,
     * counted per Indian day. Returns false when the request has to wait.
     */
    @Synchronized private fun allowRequest(): Boolean {
        val now = System.currentTimeMillis()
        val day = (now + IST_OFFSET_MS) / DAY_MS
        if (day != dayNumber) { dayNumber = day; dayCount = 0 }
        if (dayCount >= DAY_CAP || now - lastRequest < GAP_MS) return false
        lastRequest = now
        dayCount++
        return true
    }

    private fun open(url: String, method: String, body: String?, auth: String?): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Accept", "application/json")
        if (auth != null) conn.setRequestProperty("Authorization", auth)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return conn
    }

    private fun send(conn: HttpURLConnection): Pair<Int, String> = try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
    } finally {
        conn.disconnect()
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun istTime(ms: Long): String =
        SimpleDateFormat("d MMM, HH:mm", Locale.ENGLISH).apply { timeZone = TimeZone.getTimeZone("Asia/Kolkata") }.format(ms)
}
