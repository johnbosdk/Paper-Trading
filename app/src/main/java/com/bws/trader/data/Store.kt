package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.ChainRow
import com.bws.trader.core.EngineConfig
import com.bws.trader.core.EngineState
import com.bws.trader.core.Equity
import com.bws.trader.core.EquityParser
import com.bws.trader.core.FnoData
import com.bws.trader.core.FnoUnderlying
import com.bws.trader.core.Contract
import com.bws.trader.core.Order
import com.bws.trader.core.PendingOrder
import com.bws.trader.core.IndexListParser
import com.bws.trader.core.Position
import com.bws.trader.core.ScanHit
import com.bws.trader.core.SignalRow
import com.bws.trader.core.Trade
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Everything the app remembers, kept in SharedPreferences / app files as JSON. Paper account access goes through [lock]. */
object Store {
    val lock = Any()
    private const val PREFS = "bws_store"

    val DEFAULT_WATCHLIST = listOf(
        "NIFTY", "BANKNIFTY", "RELIANCE", "HDFCBANK", "ICICIBANK", "SBIN", "INFY", "TCS", "BHARTIARTL", "LT",
        "ITC", "AXISBANK", "BAJFINANCE", "M&M", "MARUTI", "TATASTEEL", "SUNPHARMA",
    )

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── Watchlist ──
    fun watchlist(ctx: Context): List<String> {
        val raw = p(ctx).getString("watchlist", null) ?: return DEFAULT_WATCHLIST
        return raw.split(",").map { com.bws.trader.core.Commodities.migrate(it.trim().uppercase()) }.filter { it.isNotEmpty() }.distinct()
    }

    // ── MCX rupee estimates ──
    fun usdInr(ctx: Context): Double = p(ctx).getString("usdInr", null)?.toDoubleOrNull() ?: Double.NaN
    fun setUsdInr(ctx: Context, v: Double) = p(ctx).edit().putString("usdInr", v.toString()).apply()
    fun calibration(ctx: Context, base: String): Double = p(ctx).getString("cal_$base", null)?.toDoubleOrNull() ?: 1.0
    fun setCalibration(ctx: Context, base: String, v: Double) = p(ctx).edit().putString("cal_$base", v.toString()).apply()
    fun lastMcxBar(ctx: Context) = p(ctx).getLong("lastMcxBar", 0L)
    fun setLastMcxBar(ctx: Context, t: Long) = p(ctx).edit().putLong("lastMcxBar", t).apply()
    /** Day (yyyy-mm-dd) the morning swing check last ran. */
    fun lastSwingDay(ctx: Context) = p(ctx).getString("lastSwingDay", "") ?: ""
    fun setLastSwingDay(ctx: Context, d: String) = p(ctx).edit().putString("lastSwingDay", d).apply()
    /** Daily candles from the last swing check (for the stock screen). */
    val dailyCache = java.util.concurrent.ConcurrentHashMap<String, List<com.bws.trader.core.Candle>>()
    fun lastNseFetch(ctx: Context) = p(ctx).getLong("lastNseFetch", 0L)
    fun setLastNseFetch(ctx: Context, t: Long) = p(ctx).edit().putLong("lastNseFetch", t).apply()

    fun setWatchlist(ctx: Context, list: List<String>) {
        p(ctx).edit().putString("watchlist", list.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().joinToString(",")).apply()
    }

    /** Manual lists: 1 = My list, 4 and 5 = extra lists. (2 and 3 are the automatic BUY lists.) */
    val MANUAL_LISTS = listOf(1, 4, 5)

    fun manualList(ctx: Context, idx: Int): List<String> {
        if (idx == 1) return watchlist(ctx)
        val raw = p(ctx).getString("watchlist$idx", "") ?: ""
        return raw.split(",").map { com.bws.trader.core.Commodities.migrate(it.trim().uppercase()) }.filter { it.isNotEmpty() }.distinct()
    }

    fun setManualList(ctx: Context, idx: Int, list: List<String>) {
        if (idx == 1) { setWatchlist(ctx, list); return }
        p(ctx).edit().putString("watchlist$idx", list.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().joinToString(",")).apply()
    }

    /** Every stock in any manual list (these get live signals and auto paper-trades). */
    fun allManual(ctx: Context): List<String> = MANUAL_LISTS.flatMap { manualList(ctx, it) }.distinct()

    // ── Automatic BUY lists (scanner) ──
    fun scanOn(ctx: Context) = p(ctx).getBoolean("scanOn", true)
    /** How often prices update: 1, 30 or 60 seconds or 300 (5 minutes), also in the background via LiveService; 0 = every 15 minutes (WorkManager). */
    fun liveSec(ctx: Context) = p(ctx).getInt("liveSec", 60)
    fun setLiveSec(ctx: Context, s: Int) = p(ctx).edit().putInt("liveSec", s).apply()

    /** Upstox login for live prices. The secret stays in this app's private storage and is only ever sent to Upstox. */
    fun upstoxKey(ctx: Context) = p(ctx).getString("upstoxKey", "") ?: ""
    fun upstoxSecret(ctx: Context) = p(ctx).getString("upstoxSecret", "") ?: ""
    fun upstoxRedirect(ctx: Context) = p(ctx).getString("upstoxRedirect", "https://127.0.0.1")?.takeIf { it.isNotBlank() } ?: "https://127.0.0.1"
    fun setUpstoxApp(ctx: Context, key: String, secret: String, redirect: String) {
        p(ctx).edit().putString("upstoxKey", key.trim()).putString("upstoxSecret", secret.trim())
            .putString("upstoxRedirect", redirect.trim()).apply()
    }
    fun upstoxToken(ctx: Context) = p(ctx).getString("upstoxToken", "") ?: ""
    fun upstoxTokenTime(ctx: Context) = p(ctx).getLong("upstoxTokenTime", 0L)
    fun setUpstoxToken(ctx: Context, token: String, time: Long) {
        p(ctx).edit().putString("upstoxToken", token).putLong("upstoxTokenTime", time).apply()
    }
    /** The share and index list from Upstox (JSON), and when it was saved. */
    fun upstoxMap(ctx: Context) = p(ctx).getString("upstoxMap", "") ?: ""
    fun upstoxMapTime(ctx: Context) = p(ctx).getLong("upstoxMapTime", 0L)
    fun setUpstoxMap(ctx: Context, json: String, time: Long) {
        p(ctx).edit().putString("upstoxMap", json).putLong("upstoxMapTime", time).apply()
    }
    /** Upstox analytics token (one year, read-only). Optional: when saved it replaces the daily login. */
    fun upstoxAnalytics(ctx: Context) = p(ctx).getString("upstoxAnalytics", "") ?: ""
    fun setUpstoxAnalytics(ctx: Context, token: String) {
        p(ctx).edit().putString("upstoxAnalytics", token).apply()
    }

    /** Fyers backup prices: your own Fyers app (ID, secret, redirect URL) and today's login. */
    /** The broker picked in Settings ("Upstox" or "Fyers"), kept across screens and restarts. */
    fun broker(ctx: Context) = p(ctx).getString("broker", "Upstox") ?: "Upstox"
    fun setBroker(ctx: Context, name: String) { p(ctx).edit().putString("broker", name).apply() }
    fun fyersAppId(ctx: Context) = p(ctx).getString("fyersAppId", "") ?: ""
    fun fyersSecret(ctx: Context) = p(ctx).getString("fyersSecret", "") ?: ""
    fun fyersRedirect(ctx: Context) = p(ctx).getString("fyersRedirect", "")?.takeIf { it.isNotBlank() } ?: "https://127.0.0.1"
    fun setFyersApp(ctx: Context, id: String, secret: String, redirect: String) {
        p(ctx).edit().putString("fyersAppId", id.trim()).putString("fyersSecret", secret.trim())
            .putString("fyersRedirect", redirect.trim()).apply()
    }
    fun fyersToken(ctx: Context) = p(ctx).getString("fyersToken", "") ?: ""
    fun fyersTokenTime(ctx: Context) = p(ctx).getLong("fyersTokenTime", 0L)
    fun setFyersToken(ctx: Context, token: String, time: Long) {
        p(ctx).edit().putString("fyersToken", token).putLong("fyersTokenTime", time).apply()
    }
    /** Fyers refresh token (about 15 days): renews today's login with your PIN, without the browser login. */
    fun fyersRefresh(ctx: Context) = p(ctx).getString("fyersRefresh", "") ?: ""
    fun fyersRefreshTime(ctx: Context) = p(ctx).getLong("fyersRefreshTime", 0L)
    fun setFyersRefresh(ctx: Context, token: String, time: Long) {
        p(ctx).edit().putString("fyersRefresh", token).putLong("fyersRefreshTime", time).apply()
    }
    fun scanUniverse(ctx: Context) = p(ctx).getString("scanUniverse", "NIFTY200") ?: "NIFTY200"
    fun setScan(ctx: Context, on: Boolean, universe: String) =
        p(ctx).edit().putBoolean("scanOn", on).putString("scanUniverse", universe).apply()
    fun lastScanKey(ctx: Context) = p(ctx).getString("lastScanKey", "") ?: ""
    fun setLastScanKey(ctx: Context, k: String) = p(ctx).edit().putString("lastScanKey", k).apply()

    /** Whether the market scan should run (lists 2 / 3, whole-market or movers trading). */
    fun needsScan(ctx: Context) = scanOn(ctx) || config(ctx).let { it.tradeMarket || it.tradeMovers }

    // ── Speed: screens re-read saved data every second; parse it only when it actually changed ──
    private val parsed = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Any?>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> cached(ctx: Context, key: String, parse: (String?) -> T): T {
        val raw = p(ctx).getString(key, null)
        val hit = parsed[key]
        if (hit != null && (hit.first === raw || hit.first == (raw ?: ""))) return hit.second as T
        val v = parse(raw)
        parsed[key] = (raw ?: "") to v
        return v
    }

    /** Read-only, cached copy of the paper account for the screens. Trading code uses state(), which it can change. */
    fun stateView(ctx: Context): EngineState = cached(ctx, "engine") { state(ctx) }

    // Today's movers (list 7), worked out at each scan.
    fun movers(ctx: Context): com.bws.trader.core.MoversResult? = cached(ctx, "movers") { moversParse(it) }

    private fun moversParse(raw: String?): com.bws.trader.core.MoversResult? {
        if (raw == null) return null
        return runCatching {
            val o = JSONObject(raw)
            fun list(k: String) = o.getJSONArray(k).let { a ->
                (0 until a.length()).map { i ->
                    val x = a.getJSONObject(i)
                    com.bws.trader.core.Mover(x.getString("s"), x.getDouble("l"), x.getDouble("p"), x.getDouble("v"),
                        x.optString("ol", ""), x.optDouble("op", Double.NaN), x.optInt("lot", 0))
                }
            }
            com.bws.trader.core.MoversResult(o.getLong("t"), list("g"), list("d"), list("a"),
                if (o.has("o")) list("o") else emptyList())
        }.getOrNull()
    }

    fun saveMovers(ctx: Context, m: com.bws.trader.core.MoversResult) {
        fun arr(l: List<com.bws.trader.core.Mover>) = JSONArray().also { a ->
            l.forEach {
                a.put(JSONObject().put("s", it.symbol).put("l", safe(it.last)).put("p", safe(it.pct)).put("v", safe(it.turnover))
                    .put("ol", it.optLabel).put("op", safe(it.optPremium)).put("lot", it.lot))
            }
        }
        p(ctx).edit().putString("movers", JSONObject().put("t", m.time).put("g", arr(m.gainers)).put("d", arr(m.losers))
            .put("a", arr(m.active)).put("o", arr(m.options)).toString()).apply()
    }

    class ScanResult(val time: Long, val scanned: Int, val universe: String, val stocks: List<ScanHit>, val options: List<ScanHit>)

    fun scanResult(ctx: Context): ScanResult? = cached(ctx, "scanResult") { scanParse(it) }

    private fun scanParse(raw: String?): ScanResult? {
        if (raw == null) return null
        return runCatching {
            val o = JSONObject(raw)
            fun hits(a: JSONArray) = (0 until a.length()).map { i ->
                val x = a.getJSONObject(i)
                ScanHit(x.getString("s"), x.getString("a"), x.getLong("t"), x.getDouble("c"), x.getDouble("pc"), x.getInt("b"),
                    x.getDouble("r"), x.getDouble("sl"), x.getDouble("tp"), x.getBoolean("f"), x.optString("ol", ""),
                    x.optDouble("op", 0.0), x.optInt("lot", 0), x.optDouble("e", Double.NaN))
            }
            ScanResult(o.getLong("time"), o.getInt("n"), o.optString("u", ""), hits(o.getJSONArray("stocks")), hits(o.getJSONArray("options")))
        }.getOrNull()
    }

    fun saveScanResult(ctx: Context, r: ScanResult) {
        fun arr(l: List<ScanHit>) = JSONArray().also { a ->
            l.forEach { h ->
                a.put(JSONObject().put("s", h.symbol).put("a", h.action).put("t", h.signalTime).put("c", h.close)
                    .put("pc", h.prevClose).put("b", h.bull).put("r", safe(h.rsi)).put("sl", safe(h.stop)).put("tp", safe(h.target))
                    .put("f", h.isFno).put("ol", h.optLabel).put("op", safe(h.optPremium)).put("lot", h.lotSize).put("e", safe(h.entry)))
            }
        }
        val o = JSONObject().put("time", r.time).put("n", r.scanned).put("u", r.universe)
            .put("stocks", arr(r.stocks)).put("options", arr(r.options))
        p(ctx).edit().putString("scanResult", o.toString()).apply()
    }

    // NSE index constituents (Nifty 100 / 200 / 500), kept as files
    fun indexFile(ctx: Context, universe: String) = File(ctx.applicationContext.filesDir, "${universe.lowercase()}.csv")

    fun indexList(ctx: Context, universe: String): List<String> =
        runCatching { indexFile(ctx, universe).takeIf { it.exists() }?.readText()?.let { IndexListParser.parse(it) } }.getOrNull().orEmpty()

    // ── Settings ──
    fun config(ctx: Context): EngineConfig {
        val s = p(ctx)
        val d = EngineConfig()
        return d.copy(
            capital = s.getString("capital", null)?.toDoubleOrNull() ?: d.capital,
            riskPct = s.getString("riskPct", null)?.toDoubleOrNull() ?: d.riskPct,
            maxPositions = s.getInt("maxPositions", d.maxPositions),
            allowShorts = s.getBoolean("allowShorts", d.allowShorts),
            autoTrade = s.getBoolean("autoTrade", d.autoTrade),
            autoStocks = s.getBoolean("autoStocks", d.autoStocks),
            autoFno = s.getBoolean("autoFno", d.autoFno),
            autoMcx = s.getBoolean("autoMcx", d.autoMcx),
            tradeMarket = s.getBoolean("tradeMarket", d.tradeMarket),
            tradeMovers = s.getBoolean("tradeMovers", d.tradeMovers),
            fnoMode = s.getString("fnoMode", d.fnoMode) ?: d.fnoMode,
            futMarginPct = s.getString("futMarginPct", null)?.toDoubleOrNull() ?: d.futMarginPct,
            optBudgetPct = s.getString("optBudgetPct", null)?.toDoubleOrNull() ?: d.optBudgetPct,
            strategy = s.getString("strategy", d.strategy) ?: d.strategy,
            swing = s.getBoolean("swing", d.swing),
        )
    }

    fun saveConfig(ctx: Context, c: EngineConfig) {
        p(ctx).edit()
            .putString("capital", c.capital.toString())
            .putString("riskPct", c.riskPct.toString())
            .putInt("maxPositions", c.maxPositions)
            .putBoolean("allowShorts", c.allowShorts)
            .putBoolean("autoTrade", c.autoTrade)
            .putBoolean("autoStocks", c.autoStocks)
            .putBoolean("autoFno", c.autoFno)
            .putBoolean("autoMcx", c.autoMcx)
            .putBoolean("tradeMarket", c.tradeMarket)
            .putBoolean("tradeMovers", c.tradeMovers)
            .putString("fnoMode", c.fnoMode)
            .putString("futMarginPct", c.futMarginPct.toString())
            .putString("optBudgetPct", c.optBudgetPct.toString())
            .putString("strategy", c.strategy)
            .putBoolean("swing", c.swing)
            .apply()
    }

    fun notifySignals(ctx: Context) = p(ctx).getBoolean("notifySignals", true)
    fun notifyTrades(ctx: Context) = p(ctx).getBoolean("notifyTrades", true)
    fun setNotify(ctx: Context, signals: Boolean, trades: Boolean) =
        p(ctx).edit().putBoolean("notifySignals", signals).putBoolean("notifyTrades", trades).apply()

    // ── Status ──
    fun lastBar(ctx: Context) = p(ctx).getLong("lastBar", 0L)
    fun setLastBar(ctx: Context, t: Long) = p(ctx).edit().putLong("lastBar", t).apply()
    fun status(ctx: Context) = p(ctx).getString("status", "Tap refresh to load prices") ?: ""
    fun setStatus(ctx: Context, s: String) = p(ctx).edit().putString("status", s).apply()

    // ── Prices and signals ──
    fun ltp(ctx: Context): Map<String, Double> = cached(ctx, "ltp") { raw ->
        val o = JSONObject(raw ?: "{}")
        val out = HashMap<String, Double>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k: String = keys.next()
            out[k] = o.getDouble(k)
        }
        out
    }

    fun saveLtp(ctx: Context, m: Map<String, Double>) {
        val o = JSONObject(); m.forEach { (k, v) -> if (!v.isNaN()) o.put(k, v) }
        p(ctx).edit().putString("ltp", o.toString()).apply()
    }

    fun signals(ctx: Context): List<SignalRow> = cached(ctx, "signals") { raw -> signalsParse(raw) }

    private fun signalsParse(raw: String?): List<SignalRow> {
        val a = JSONArray(raw ?: "[]")
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            SignalRow(
                o.getString("symbol"), o.getDouble("close"), o.getDouble("prevClose"), o.getInt("signal"),
                o.getInt("bull"), o.getInt("bear"), o.getDouble("rsi"), o.getDouble("stop"), o.getDouble("target"),
                o.getBoolean("volSpike"), o.getLong("barTime"), o.getBoolean("newSignal"), o.optDouble("atr", Double.NaN),
                o.optString("action", ""), o.optDouble("entry", Double.NaN),
            )
        }
    }

    fun saveSignals(ctx: Context, rows: List<SignalRow>) {
        val a = JSONArray()
        rows.forEach { r ->
            a.put(JSONObject().put("symbol", r.symbol).put("close", r.close).put("prevClose", r.prevClose)
                .put("signal", r.signal).put("bull", r.bull).put("bear", r.bear).put("rsi", safe(r.rsi))
                .put("stop", safe(r.stop)).put("target", safe(r.target)).put("volSpike", r.volSpike)
                .put("barTime", r.barTime).put("newSignal", r.newSignal).put("atr", safe(r.atr)).put("action", r.action).put("entry", safe(r.entry)))
        }
        p(ctx).edit().putString("signals", a.toString()).apply()
    }

    private fun safe(x: Double) = if (x.isNaN() || x.isInfinite()) 0.0 else x

    // ── Paper account ──
    fun state(ctx: Context): EngineState {
        val raw = p(ctx).getString("engine", null) ?: return EngineState()
        val o = JSONObject(raw)
        val st = EngineState(day = o.optString("day", ""), dayPnl = o.optDouble("dayPnl", 0.0))
        val ps = o.optJSONArray("positions") ?: JSONArray()
        for (i in 0 until ps.length()) {
            val x = ps.getJSONObject(i)
            val entry = x.getDouble("entry")
            st.positions[x.getString("symbol")] = Position(
                x.getString("symbol"), x.getString("side"), x.getInt("qty"), entry,
                x.getDouble("sl"), x.getDouble("tp"), x.getLong("entryTime"), x.getLong("barTime"), x.optString("source", "signal"),
                x.optString("product", "EQ"), x.optInt("lotSize", 1), x.optString("optType", ""), x.optDouble("strike", 0.0),
                x.optString("expiry", ""), x.optDouble("sigma", 0.0), x.optDouble("spotEntry", entry),
                x.optBoolean("trailing", false), x.optBoolean("swing", false),
            )
        }
        val ts = o.optJSONArray("trades") ?: JSONArray()
        for (i in 0 until ts.length()) {
            val x = ts.getJSONObject(i)
            st.trades.add(Trade(
                x.getString("symbol"), x.getString("side"), x.getInt("qty"), x.getLong("entryTime"), x.getDouble("entry"),
                x.getLong("exitTime"), x.getDouble("exit"), x.getString("reason"), x.getDouble("gross"),
                x.getDouble("costs"), x.getDouble("net"), x.optString("label", x.getString("symbol")), x.optString("product", "EQ"),
            ))
        }
        val os = o.optJSONArray("orders") ?: JSONArray()
        for (i in 0 until os.length()) {
            val x = os.getJSONObject(i)
            st.orders.add(Order(x.getLong("time"), x.getString("symbol"), x.getString("side"), x.getInt("qty"),
                x.getDouble("price"), x.getString("tag"), x.optString("label", x.getString("symbol")), x.optString("product", "EQ")))
        }
        val pd = o.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pd.length()) {
            val x = pd.getJSONObject(i)
            st.pending.add(PendingOrder(
                x.getLong("id"), x.getString("symbol"), x.getString("spotSide"), x.getInt("size"), x.getDouble("limit"),
                Contract(x.optString("product", "EQ"), x.optInt("lotSize", 1), x.optString("optType", ""),
                    x.optDouble("strike", 0.0), x.optString("expiry", ""), x.optDouble("sigma", 0.0)),
                x.getDouble("atr"), x.getLong("placed"), x.optString("label", x.getString("symbol")),
                x.optDouble("sl", Double.NaN), x.optDouble("tp", Double.NaN),
            ))
        }
        return st
    }

    fun saveState(ctx: Context, st: EngineState) {
        val ps = JSONArray()
        st.positions.values.forEach { x ->
            ps.put(JSONObject().put("symbol", x.symbol).put("side", x.side).put("qty", x.qty).put("entry", x.entry)
                .put("sl", x.sl).put("tp", x.tp).put("entryTime", x.entryTime).put("barTime", x.barTime).put("source", x.source)
                .put("product", x.product).put("lotSize", x.lotSize).put("optType", x.optType).put("strike", x.strike)
                .put("expiry", x.expiry).put("sigma", x.sigma).put("spotEntry", x.spotEntry).put("trailing", x.trailing).put("swing", x.swing))
        }
        val ts = JSONArray()
        st.trades.takeLast(2000).forEach { x ->
            ts.put(JSONObject().put("symbol", x.symbol).put("side", x.side).put("qty", x.qty).put("entryTime", x.entryTime)
                .put("entry", x.entry).put("exitTime", x.exitTime).put("exit", x.exit).put("reason", x.reason)
                .put("gross", x.gross).put("costs", x.costs).put("net", x.net).put("label", x.label).put("product", x.product))
        }
        val os = JSONArray()
        st.orders.takeLast(2000).forEach { x ->
            os.put(JSONObject().put("time", x.time).put("symbol", x.symbol).put("side", x.side).put("qty", x.qty)
                .put("price", x.price).put("tag", x.tag).put("label", x.label).put("product", x.product))
        }
        val pd = JSONArray()
        st.pending.forEach { x ->
            pd.put(JSONObject().put("id", x.id).put("symbol", x.symbol).put("spotSide", x.spotSide).put("size", x.size)
                .put("limit", x.limit).put("product", x.contract.product).put("lotSize", x.contract.lotSize)
                .put("optType", x.contract.optType).put("strike", x.contract.strike).put("expiry", x.contract.expiry)
                .put("sigma", x.contract.sigma).put("atr", safe(x.atr)).put("placed", x.placedTime).put("label", x.label)
                .put("sl", safe(x.stopLoss)).put("tp", safe(x.target)))
        }
        val o = JSONObject().put("day", st.day).put("dayPnl", st.dayPnl).put("positions", ps).put("trades", ts).put("orders", os)
            .put("pending", pd)
        p(ctx).edit().putString("engine", o.toString()).apply()
    }

    fun resetAccount(ctx: Context) {
        synchronized(lock) { p(ctx).edit().remove("engine").putLong("lastBar", 0L).apply() }
    }

    // ── All NSE stocks (NSE's EQUITY_L.csv kept as a file, parsed once) ──
    @Volatile private var eqCache: List<Equity>? = null

    fun equitiesFile(ctx: Context) = File(ctx.applicationContext.filesDir, "equities.csv")

    fun equities(ctx: Context): List<Equity> {
        eqCache?.let { return it }
        synchronized(this) {
            if (eqCache == null) {
                eqCache = runCatching { equitiesFile(ctx).takeIf { it.exists() }?.readText()?.let { EquityParser.parse(it) } }
                    .getOrNull() ?: emptyList()
            }
            return eqCache!!
        }
    }

    fun saveEquities(ctx: Context, csv: String, parsed: List<Equity>) {
        synchronized(this) {
            equitiesFile(ctx).writeText(csv)
            eqCache = parsed
        }
    }

    // ── NSE F&O list (kept in a file, cached in memory) ──
    @Volatile private var fnoCache: FnoData? = null
    @Volatile private var fnoLoaded = false

    private fun fnoFile(ctx: Context) = File(ctx.applicationContext.filesDir, "fno.json")

    fun fno(ctx: Context): FnoData? {
        if (fnoLoaded) return fnoCache
        synchronized(this) {
            if (!fnoLoaded) {
                fnoCache = runCatching { fnoFile(ctx).takeIf { it.exists() }?.readText()?.let { fnoFromJson(it) } }.getOrNull()
                fnoLoaded = true
            }
        }
        return fnoCache
    }

    fun saveFno(ctx: Context, d: FnoData) {
        synchronized(this) {
            fnoFile(ctx).writeText(fnoToJson(d))
            fnoCache = d
            fnoLoaded = true
        }
    }

    private fun fnoToJson(d: FnoData): String {
        val items = JSONArray()
        d.items.values.sortedBy { it.symbol }.forEach { u ->
            val ch = JSONArray()
            u.chain.forEach { r -> ch.put(JSONArray().put(r.strike).put(r.ceSettle).put(r.ceOi).put(r.peSettle).put(r.peOi)) }
            items.put(JSONObject().put("s", u.symbol).put("idx", u.isIndex).put("lot", u.lotSize)
                .put("fe", JSONArray(u.futExpiries)).put("oe", JSONArray(u.optExpiries)).put("px", u.underlyingPx).put("ch", ch))
        }
        return JSONObject().put("asOf", d.asOf).put("items", items).toString()
    }

    private fun fnoFromJson(s: String): FnoData {
        val o = JSONObject(s)
        val a = o.getJSONArray("items")
        val m = HashMap<String, FnoUnderlying>()
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            val fe = x.getJSONArray("fe"); val oe = x.getJSONArray("oe"); val ch = x.getJSONArray("ch")
            val chain = (0 until ch.length()).map { j ->
                val r = ch.getJSONArray(j)
                ChainRow(r.getDouble(0), r.getDouble(1), r.getLong(2), r.getDouble(3), r.getLong(4))
            }
            val sym = x.getString("s")
            m[sym] = FnoUnderlying(sym, x.getBoolean("idx"), x.getInt("lot"),
                (0 until fe.length()).map { fe.getString(it) }, (0 until oe.length()).map { oe.getString(it) },
                x.getDouble("px"), chain)
        }
        return FnoData(o.getString("asOf"), m)
    }
}
