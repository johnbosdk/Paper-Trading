package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.ChainRow
import com.bws.trader.core.EngineConfig
import com.bws.trader.core.EngineState
import com.bws.trader.core.Equity
import com.bws.trader.core.EquityParser
import com.bws.trader.core.FnoData
import com.bws.trader.core.FnoUnderlying
import com.bws.trader.core.Order
import com.bws.trader.core.Position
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
        return raw.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
    }

    fun setWatchlist(ctx: Context, list: List<String>) {
        p(ctx).edit().putString("watchlist", list.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().joinToString(",")).apply()
    }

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
            fnoMode = s.getString("fnoMode", d.fnoMode) ?: d.fnoMode,
            futMarginPct = s.getString("futMarginPct", null)?.toDoubleOrNull() ?: d.futMarginPct,
            optBudgetPct = s.getString("optBudgetPct", null)?.toDoubleOrNull() ?: d.optBudgetPct,
        )
    }

    fun saveConfig(ctx: Context, c: EngineConfig) {
        p(ctx).edit()
            .putString("capital", c.capital.toString())
            .putString("riskPct", c.riskPct.toString())
            .putInt("maxPositions", c.maxPositions)
            .putBoolean("allowShorts", c.allowShorts)
            .putBoolean("autoTrade", c.autoTrade)
            .putString("fnoMode", c.fnoMode)
            .putString("futMarginPct", c.futMarginPct.toString())
            .putString("optBudgetPct", c.optBudgetPct.toString())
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
    fun ltp(ctx: Context): Map<String, Double> {
        val o = JSONObject(p(ctx).getString("ltp", "{}") ?: "{}")
        return o.keys().asSequence().associateWith { o.getDouble(it) }
    }

    fun saveLtp(ctx: Context, m: Map<String, Double>) {
        val o = JSONObject(); m.forEach { (k, v) -> if (!v.isNaN()) o.put(k, v) }
        p(ctx).edit().putString("ltp", o.toString()).apply()
    }

    fun signals(ctx: Context): List<SignalRow> {
        val a = JSONArray(p(ctx).getString("signals", "[]") ?: "[]")
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            SignalRow(
                o.getString("symbol"), o.getDouble("close"), o.getDouble("prevClose"), o.getInt("signal"),
                o.getInt("bull"), o.getInt("bear"), o.getDouble("rsi"), o.getDouble("stop"), o.getDouble("target"),
                o.getBoolean("volSpike"), o.getLong("barTime"), o.getBoolean("newSignal"), o.optDouble("atr", Double.NaN),
                o.optString("action", ""),
            )
        }
    }

    fun saveSignals(ctx: Context, rows: List<SignalRow>) {
        val a = JSONArray()
        rows.forEach { r ->
            a.put(JSONObject().put("symbol", r.symbol).put("close", r.close).put("prevClose", r.prevClose)
                .put("signal", r.signal).put("bull", r.bull).put("bear", r.bear).put("rsi", safe(r.rsi))
                .put("stop", safe(r.stop)).put("target", safe(r.target)).put("volSpike", r.volSpike)
                .put("barTime", r.barTime).put("newSignal", r.newSignal).put("atr", safe(r.atr)).put("action", r.action))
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
        return st
    }

    fun saveState(ctx: Context, st: EngineState) {
        val ps = JSONArray()
        st.positions.values.forEach { x ->
            ps.put(JSONObject().put("symbol", x.symbol).put("side", x.side).put("qty", x.qty).put("entry", x.entry)
                .put("sl", x.sl).put("tp", x.tp).put("entryTime", x.entryTime).put("barTime", x.barTime).put("source", x.source)
                .put("product", x.product).put("lotSize", x.lotSize).put("optType", x.optType).put("strike", x.strike)
                .put("expiry", x.expiry).put("sigma", x.sigma).put("spotEntry", x.spotEntry))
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
        val o = JSONObject().put("day", st.day).put("dayPnl", st.dayPnl).put("positions", ps).put("trades", ts).put("orders", os)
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
