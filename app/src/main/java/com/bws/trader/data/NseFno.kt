package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.EquityParser
import com.bws.trader.core.FnoParser
import com.bws.trader.core.IndexListParser
import com.bws.trader.core.IST
import java.io.ByteArrayInputStream
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream

/**
 * Downloads NSE's daily F&O bhavcopy (all stock and index futures and options: lot sizes, expiries,
 * strikes, settlement prices, open interest). Published every trading evening.
 */
object NseFno {
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val ymd = DateTimeFormatter.ofPattern("yyyyMMdd")

    private fun get(url: String): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept", "*/*")
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        c.setRequestProperty("Referer", "https://www.nseindia.com/")
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        return try {
            val code = c.responseCode
            code to (if (code == 200) c.inputStream.use { it.readBytes() } else ByteArray(0))
        } finally {
            c.disconnect()
        }
    }

    /** Returns a message for the user. */
    fun download(ctx: Context): String {
        if (CookieHandler.getDefault() == null) CookieHandler.setDefault(CookieManager())
        runCatching { get("https://www.nseindia.com/") }   // NSE sets cookies here
        var day = LocalDate.now(IST)
        var tries = 0
        var lastError = ""
        while (tries < 10) {
            if (day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY) {
                tries++
                val url = "https://nsearchives.nseindia.com/content/fo/BhavCopy_NSE_FO_0_0_0_${day.format(ymd)}_F_0000.csv.zip"
                try {
                    val (code, bytes) = get(url)
                    if (code == 200 && bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
                        val csv = ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                            z.nextEntry ?: error("Empty zip")
                            z.readBytes().toString(Charsets.UTF_8)
                        }
                        val data = FnoParser.parse(csv)
                        if (data.items.isEmpty()) error("No contracts in file")
                        Store.saveFno(ctx, data)
                        val stocks = data.items.values.count { !it.isIndex }
                        val idx = data.items.values.count { it.isIndex }
                        return "F&O list updated: $stocks stocks + $idx indices (NSE file of ${data.asOf.ifEmpty { day.toString() }})"
                    }
                    lastError = "HTTP $code"
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                }
            }
            day = day.minusDays(1)
        }
        return "Couldn't download the F&O list from NSE ($lastError). NSE sometimes blocks apps; try again later or on Wi-Fi."
    }

    /** Downloads NSE's list of all listed stocks (EQUITY_L.csv). Returns a message for the user. */
    fun downloadEquities(ctx: Context): String {
        if (CookieHandler.getDefault() == null) CookieHandler.setDefault(CookieManager())
        runCatching { get("https://www.nseindia.com/") }
        var last = ""
        for (url in listOf(
            "https://nsearchives.nseindia.com/content/equities/EQUITY_L.csv",
            "https://archives.nseindia.com/content/equities/EQUITY_L.csv",
        )) {
            try {
                val (code, bytes) = get(url)
                if (code == 200 && bytes.isNotEmpty()) {
                    val text = bytes.toString(Charsets.UTF_8)
                    val list = EquityParser.parse(text)
                    if (list.size < 500) error("only ${list.size} rows")
                    Store.saveEquities(ctx, text, list)
                    return "Stock list updated: ${list.size} NSE stocks"
                }
                last = "HTTP $code"
            } catch (e: Exception) {
                last = e.message ?: e.javaClass.simpleName
            }
        }
        return "Couldn't download the NSE stock list ($last). Try again later or on Wi-Fi."
    }

    /** Downloads an NSE index's constituents (NIFTY100 / NIFTY200 / NIFTY500) if missing or older than 7 days. */
    fun ensureIndexList(ctx: Context, universe: String): List<String> {
        val f = Store.indexFile(ctx, universe)
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 86_400_000
        if (!fresh) {
            if (CookieHandler.getDefault() == null) CookieHandler.setDefault(CookieManager())
            runCatching { get("https://www.nseindia.com/") }
            val name = "ind_${universe.lowercase()}list.csv"
            for (base in listOf("https://nsearchives.nseindia.com/content/indices/", "https://archives.nseindia.com/content/indices/")) {
                val ok = runCatching {
                    val (code, bytes) = get(base + name)
                    if (code == 200 && bytes.isNotEmpty()) {
                        val text = bytes.toString(Charsets.UTF_8)
                        if (IndexListParser.parse(text).size >= 50) { f.writeText(text); true } else false
                    } else false
                }.getOrDefault(false)
                if (ok) break
            }
        }
        return Store.indexList(ctx, universe)
    }

    /** True if the saved stock list is missing or more than 7 days old. */
    fun equitiesStale(ctx: Context): Boolean {
        val f = Store.equitiesFile(ctx)
        return !f.exists() || System.currentTimeMillis() - f.lastModified() > 7L * 86_400_000
    }

    /** True if the saved list is missing or more than 3 days old. */
    fun isStale(ctx: Context): Boolean {
        val d = Store.fno(ctx) ?: return true
        val asOf = runCatching { LocalDate.parse(d.asOf) }.getOrNull() ?: return true
        return asOf.isBefore(LocalDate.now(IST).minusDays(3))
    }
}
