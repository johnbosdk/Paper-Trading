package com.bws.trader.data

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.bws.trader.R
import com.bws.trader.core.Candle
import com.bws.trader.core.Commodities
import com.bws.trader.core.ContractPicker
import com.bws.trader.core.IST
import com.bws.trader.core.Indicators
import com.bws.trader.core.PaperEngine
import com.bws.trader.core.Pricing
import com.bws.trader.core.ScanHit
import com.bws.trader.core.Strategy
import com.bws.trader.core.Scanner
import com.bws.trader.core.contractLabel
import com.bws.trader.core.Rules
import com.bws.trader.core.localDate
import com.bws.trader.core.minuteOfDay
import com.bws.trader.ui.MainActivity
import java.time.DayOfWeek
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Market {
    const val OPEN = 9 * 60 + 15
    const val CLOSE = 15 * 60 + 30
    fun isTradingDay(now: Long): Boolean {
        val d = Instant.ofEpochSecond(now).atZone(IST).dayOfWeek
        return d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY
    }
    fun isOpen(now: Long) = isTradingDay(now) && minuteOfDay(now) in OPEN until CLOSE
    /** MCX commodity session (approx. 9:00 AM - 11:30 PM, Mon-Fri). */
    fun isCommodityOpen(now: Long) = isTradingDay(now) && minuteOfDay(now) in 9 * 60 until 23 * 60 + 30
}

/** Fetch prices -> signals -> paper trades -> notifications. Used by the app and the background worker. */
object Runner {
    /** Last downloaded candles, kept in memory for charts. */
    val candleCache = ConcurrentHashMap<String, List<Candle>>()
    /** 52-week highs of NSE stocks (from Yahoo), for the A+ strategies F and H. */
    val high52 = ConcurrentHashMap<String, Double>()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * 1-second mode: between full updates, fetch just the latest price of what you hold (and open limit orders),
     * then check stops, targets and limit orders. Signals and new trades still come from the full update.
     */
    fun fastTick(ctx: Context) {
        val now = Instant.now().epochSecond
        val mod = minuteOfDay(now)
        val cfg = Store.config(ctx)
        val syms = synchronized(Store.lock) { Store.state(ctx).let { it.positions.keys + it.pending.map { o -> o.symbol } } }
            .distinct().take(20)
            .filter { if (Commodities.isCommodity(it)) Market.isCommodityOpen(now) && mod < 23 * 60 + 15 else Market.isOpen(now) && mod < cfg.squareOffMin }
        if (syms.isEmpty()) return
        val px = ConcurrentHashMap<String, Double>()
        // One batch request for all of them (Upstox takes up to 500 keys in one call, and it limits requests per user).
        runCatching { Prices.lastPrices(ctx, syms, now) }.getOrDefault(emptyMap())
            .forEach { (s, p) -> if (p > 0 && !p.isNaN()) px[s] = p }
        // Anything the batch missed is asked for one by one, as before.
        val missing = syms.filter { it !in px.keys }
        if (missing.isNotEmpty()) {
            val pool = Executors.newFixedThreadPool(minOf(6, missing.size))
            try {
                missing.map { s ->
                    pool.submit(Runnable {
                        runCatching { Prices.lastPrice(ctx, s, now) }.getOrNull()?.takeIf { it > 0 && !it.isNaN() }?.let { px[s] = it }
                    })
                }.forEach { it.get() }
            } finally {
                pool.shutdown()
            }
        }
        if (px.isEmpty()) return
        val alerts = mutableListOf<String>()
        synchronized(Store.lock) {
            Store.saveLtp(ctx, Store.ltp(ctx) + px)
            val st = Store.state(ctx)
            val nse = PaperEngine(cfg, Rules())
            val mcx = PaperEngine(cfg.copy(noNewAfterMin = 23 * 60, squareOffMin = 23 * 60 + 15), Rules())
            nse.startDay(st, now)
            val range: (String) -> Pair<Double, Double>? = { s -> px[s]?.let { it to it } }
            val barOf: (String) -> Long = { now }
            nse.checkPending(st, range, now, barOf) { !Commodities.isCommodity(it) }
            mcx.checkPending(st, range, now, barOf) { Commodities.isCommodity(it) }
            nse.checkLive(st, px.filterKeys { !Commodities.isCommodity(it) }, now)
            mcx.checkLive(st, px.filterKeys { Commodities.isCommodity(it) }, now)
            val msgs = nse.messages + mcx.messages
            if (msgs.isNotEmpty()) {
                Store.saveState(ctx, st)
                if (Store.notifyTrades(ctx)) alerts += msgs
            }
        }
        alerts.forEach { Notifier.send(ctx, "Paper trade", it) }
    }

    @Synchronized
    fun runCycle(ctx: Context): String {
        val now = Instant.now().epochSecond
        // Lists plus anything held, so stop-losses are watched even after a stock leaves a list.
        val held = synchronized(Store.lock) { Store.state(ctx).let { it.positions.keys + it.pending.map { o -> o.symbol } }.toList() }
        val prevRows = Store.signals(ctx).associateBy { it.symbol }
        // NIFTY is always fetched: the trend / strength strategies compare every stock with it.
        val nseWanted = (Store.allManual(ctx) + held + "NIFTY" + "BANKNIFTY").filter { !Commodities.isCommodity(it) }.distinct()
        // After the NSE close, NSE prices don't change: refresh them at most every 30 minutes (or for new symbols).
        val nseDue = Market.isOpen(now) || now - Store.lastNseFetch(ctx) > 1800 || nseWanted.any { it !in prevRows }
        val symbols = ((if (nseDue) nseWanted else emptyList()) + Commodities.ALL.map { it.symbol }).distinct()
        val quotes = ConcurrentHashMap<String, Quote>()
        val pool = Executors.newFixedThreadPool(6)
        try {
            symbols.map { s ->
                pool.submit(Runnable {
                    try { quotes[s] = Prices.quote(ctx, s, now) } catch (_: Exception) { }
                })
            }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        if (quotes.isEmpty()) {
            val msg = "No prices received. Check internet (or market holiday)."
            Store.setStatus(ctx, msg)
            return msg
        }
        if (nseDue && quotes.keys.any { !Commodities.isCommodity(it) }) Store.setLastNseFetch(ctx, now)

        val rules = Rules()
        val all = quotes.mapValues { it.value.candles }.filterValues { it.size > rules.long }
        all.forEach { (s, c) -> candleCache[s] = c }
        quotes.forEach { (s, q) -> if (!Commodities.isCommodity(s) && !q.high52.isNaN()) high52[s] = q.high52 }
        val fresh = all.map { (s, c) -> Indicators.snapshot(s, c, rules) }
        val rows = (prevRows + fresh.associateBy { it.symbol }).values.toList()   // keep rows not refreshed this time
        val inLists = Store.allManual(ctx).toSet() + held
        // Normally only stocks in your lists (or held) are traded; NIFTY is fetched as the benchmark either way.
        // Whole-market mode adds every stock the scanner downloaded for this same 15-minute candle
        // (Nifty 100/200/500 + all F&O stocks and indices) and all MCX commodities.
        val tradeMarket = Store.config(ctx).tradeMarket
        // Movers mode adds today's top gainers, losers and most active stocks (list 7).
        val moverSet = if (Store.config(ctx).tradeMovers) Store.movers(ctx)?.symbols.orEmpty() else emptySet()
        val newestBar = all.values.maxOfOrNull { it.last().time } ?: 0L
        val marketData: Map<String, List<Candle>> = if ((!tradeMarket && moverSet.isEmpty()) || newestBar == 0L) emptyMap()
            else candleCache.filter { (s, c) -> !Commodities.isCommodity(s) && s !in all && c.size > rules.long &&
                c.last().time == newestBar && (tradeMarket || s in moverSet) }
        val nseData = all.filterKeys { !Commodities.isCommodity(it) && it in inLists } + marketData
        val mcxData = all.filterKeys { Commodities.isCommodity(it) && (tradeMarket || it in inLists) }
        val nseRows = fresh.filter { !Commodities.isCommodity(it.symbol) && it.symbol in inLists }
        val mcxRows = fresh.filter { Commodities.isCommodity(it.symbol) && it.symbol in mcxData }
        val ltp = Store.ltp(ctx) + quotes.mapValues { it.value.ltp }.filterValues { !it.isNaN() }

        // Swing mode: daily candles (completed days) downloaded once each trading morning, outside the lock.
        // Also runs while swing positions are still held after swing mode was turned off, so they keep their
        // daily SELL exit and trailing stop (no new swing entries then).
        val swingHeld = synchronized(Store.lock) { Store.state(ctx).positions.values.filter { it.swing }.map { it.symbol } }
        val swingDaily: Map<String, List<Candle>>? = run {
            val swingOn = Store.config(ctx).swing
            if (!(swingOn || swingHeld.isNotEmpty()) || !Market.isOpen(now) || Store.lastSwingDay(ctx) == localDate(now).toString()) return@run null
            val wholeMarket = if (swingOn && Store.config(ctx).tradeMarket)
                Store.indexList(ctx, Store.scanUniverse(ctx)) + Store.fno(ctx)?.items?.values?.filter { !it.isIndex && !it.isCommodity }?.map { it.symbol }.orEmpty()
                else emptyList()
            val swingSyms = ((if (swingOn) (Store.allManual(ctx) + wholeMarket).filter { !Commodities.isCommodity(it) && !com.bws.trader.core.isIndexSymbol(it) }
                else emptyList()) + swingHeld + "NIFTY").distinct()
            val daily = ConcurrentHashMap<String, List<Candle>>()
            val dp = Executors.newFixedThreadPool(6)
            try {
                swingSyms.map { s -> dp.submit(Runnable { runCatching { daily[s] = Yahoo.daily(s, now) } }) }.forEach { it.get() }
            } finally {
                dp.shutdown()
            }
            daily.forEach { (s, c) -> Store.dailyCache[s] = c }
            daily.takeIf { it.containsKey("NIFTY") && it.size >= swingSyms.size / 2 }   // retry next cycle if the download mostly failed
        }

        val alerts = mutableListOf<Pair<String, String>>()
        synchronized(Store.lock) {
            Store.saveLtp(ctx, ltp)
            Store.saveSignals(ctx, rows)
            val st = Store.state(ctx)
            val cfg = Store.config(ctx)
            val engine = PaperEngine(cfg, rules)
            engine.startDay(st, now)
            val mod = minuteOfDay(now)
            val today = localDate(now)
            val fno = Store.fno(ctx)
            fun contractFor(sym: String, side: String, spot: Double, t: Long, candles: Map<String, List<com.bws.trader.core.Candle>>) =
                (fno?.items?.get(sym) ?: Commodities.underlying(sym, spot, localDate(t))).let { u ->
                    val product = ContractPicker.autoProduct(u, sym, cfg.fnoMode)
                    ContractPicker.pick(u, sym, product, side, spot,
                        candles[sym]?.let { Pricing.historicalVolFor(sym, it) } ?: 0.25, localDate(t))
                }?.takeIf { !(cfg.swing && it.product == "EQ") }   // swing mode: shares trade on daily candles only
            fun signalAlerts(list: List<com.bws.trader.core.SignalRow>, newest: Long) {
                if (!Store.notifySignals(ctx)) return
                list.filter { it.newSignal && it.barTime == newest }.forEach { r ->
                    alerts += (if (r.signal == 1) "BUY NOW" else "SELL NOW") + " · ${r.symbol}" to
                        "Price ${PaperEngine.fmt(r.close)}  SL ${PaperEngine.fmt(r.stop)}  TGT ${PaperEngine.fmt(r.target)}"
                }
            }

            // NSE: 9:15 AM - 3:30 PM, no new trades after 2:45, square-off 3:15.
            // Newest candle among your list stocks or (whole-market mode) the scanned market.
            val newest = maxOf(nseRows.maxOfOrNull { it.barTime } ?: 0L, nseData.values.maxOfOrNull { it.last().time } ?: 0L)
            if (Market.isOpen(now) && newest > Store.lastBar(ctx) && localDate(newest) == today) {
                val bench = all["NIFTY"] ?: candleCache["NIFTY"]
                engine.processBar(st, nseData, now, allow = { sym, side ->
                    nseData[sym]?.let { Strategy.blockReason(cfg.strategy, it, if (sym == "NIFTY") null else bench, side, high52 = high52[sym]) == null } ?: false
                }) { sym, side, spot, t -> contractFor(sym, side, spot, t, nseData) }
                signalAlerts(nseRows, newest)
                Store.setLastBar(ctx, newest)
            }
            // Swing mode: once each trading morning, check yesterday's completed DAILY candle of the stocks in your lists.
            if (swingDaily != null) {
                val bench = swingDaily["NIFTY"]
                // Buy / sell at this morning's live price (≈ the open), only prices fetched in this cycle.
                engine.processDaily(st, swingDaily.filterKeys { it != "NIFTY" }, bench,
                    { s -> quotes[s]?.ltp?.takeIf { !it.isNaN() } }, now)
                Store.setLastSwingDay(ctx, today.toString())
            }
            // MCX: 9 AM - 11:30 PM, no new trades after 11 PM, square-off 11:15 PM. Only commodities in your lists.
            val mcxEngine = PaperEngine(cfg.copy(noNewAfterMin = 23 * 60, squareOffMin = 23 * 60 + 15), rules)
            val newestMcx = mcxRows.maxOfOrNull { it.barTime } ?: 0L
            if (Market.isCommodityOpen(now) && newestMcx > Store.lastMcxBar(ctx) && localDate(newestMcx) == today) {
                mcxEngine.processBar(st, mcxData, now, allow = { sym, side ->
                    mcxData[sym]?.let { Strategy.blockReason(cfg.strategy, it, null, side) == null } ?: false   // own trend only
                }) { sym, side, spot, t -> contractFor(sym, side, spot, t, mcxData) }
                signalAlerts(mcxRows, newestMcx)
                Store.setLastMcxBar(ctx, newestMcx)
            }

            // Paper limit orders ("buy at" / "sell at"): fill when the price reaches the level, in each market's hours.
            if (st.pending.isNotEmpty()) {
                val range: (String) -> Pair<Double, Double>? = { sym ->
                    val o = st.pending.firstOrNull { it.symbol == sym }
                    val px = ltp[sym]
                    // Only candles that started after the order was placed (earlier prices can't fill it).
                    val c = all[sym]?.lastOrNull()?.takeIf { o != null && it.time >= o.placedTime }
                    when {
                        px == null && c == null -> null
                        c == null -> px!! to px
                        px == null -> c.low to c.high
                        else -> minOf(px, c.low) to maxOf(px, c.high)
                    }
                }
                val barOf: (String) -> Long = { sym -> all[sym]?.lastOrNull()?.time ?: now }
                engine.checkPending(st, range, now, barOf) { sym ->
                    !Commodities.isCommodity(sym) && Market.isOpen(now) && mod < cfg.squareOffMin }
                mcxEngine.checkPending(st, range, now, barOf) { sym ->
                    Commodities.isCommodity(sym) && Market.isCommodityOpen(now) && mod < 23 * 60 + 15 }
                if (Market.isTradingDay(now) && mod >= cfg.squareOffMin)
                    engine.cancelPending(st, { !Commodities.isCommodity(it) }, "not filled by 3:15 PM")
                if (Market.isTradingDay(now) && mod >= 23 * 60 + 15)
                    mcxEngine.cancelPending(st, { Commodities.isCommodity(it) }, "not filled by 11:15 PM")
            }

            // Live stop-loss / target between candles, then the square-offs, each in its own session.
            val nseHeld = st.positions.keys.filter { !Commodities.isCommodity(it) }.toSet()
            val mcxHeld = st.positions.keys.filter { Commodities.isCommodity(it) }.toSet()
            if (Market.isOpen(now) && mod < cfg.squareOffMin && nseHeld.isNotEmpty())
                engine.checkLive(st, ltp.filterKeys { it in nseHeld }, now)
            if (Market.isCommodityOpen(now) && mod < 23 * 60 + 15 && mcxHeld.isNotEmpty())
                mcxEngine.checkLive(st, ltp.filterKeys { it in mcxHeld }, now)
            if (Market.isTradingDay(now) && mod >= cfg.squareOffMin && nseHeld.isNotEmpty())
                engine.squareOffAll(st, { s -> ltp[s] ?: nseData[s]?.lastOrNull()?.close }, now, only = nseHeld)
            if (Market.isTradingDay(now) && mod >= 23 * 60 + 15 && mcxHeld.isNotEmpty())
                mcxEngine.squareOffAll(st, { s -> ltp[s] ?: mcxData[s]?.lastOrNull()?.close }, now, only = mcxHeld)
            if (Store.notifyTrades(ctx)) (engine.messages + mcxEngine.messages).forEach { alerts += "Paper trade" to it }
            Store.saveState(ctx, st)
        }
        alerts.forEach { (t, b) -> Notifier.send(ctx, t, b) }
        val failed = symbols.size - quotes.size
        val msg = "Updated ${Instant.ofEpochSecond(now).atZone(IST).format(timeFmt)} · ${fresh.size} prices" +
            (if (failed > 0) " · $failed failed" else "")
        Store.setStatus(ctx, msg)
        return msg
    }
}

/** Fills the automatic lists 2 (BUY now: stocks) and 3 (BUY now: options) once per 15-minute candle. */
object AutoLists {
    @Volatile var scanning = false
        private set
    private val lock = Any()
    private val names = mapOf("NIFTY100" to "Nifty 100", "NIFTY200" to "Nifty 200", "NIFTY500" to "Nifty 500")

    /** Which scan this moment belongs to: one per closed candle while open, one per day otherwise. */
    private fun scanKey(now: Long): String {
        val z = Instant.ofEpochSecond(now).atZone(IST)
        val mod = minuteOfDay(now)
        return if (Market.isTradingDay(now) && mod >= Market.OPEN + 15 && mod < Market.CLOSE) {
            val slot = Market.OPEN + ((mod - Market.OPEN) / 15) * 15
            "${z.toLocalDate()}-$slot"
        } else "closed-${z.toLocalDate()}-${if (mod >= Market.CLOSE) "pm" else "am"}"
    }

    /** Returns a status message, or null if nothing was due. force = the Scan now button. */
    fun scanIfDue(ctx: Context, force: Boolean = false): String? {
        if (!force && !Store.needsScan(ctx)) return null
        val now = Instant.now().epochSecond
        val key = scanKey(now)
        if (!force && Store.lastScanKey(ctx) == key) return null
        synchronized(lock) {
            if (!force && Store.lastScanKey(ctx) == key) return null
            scanning = true
            try {
                val universe = Store.scanUniverse(ctx)
                val indexSyms = runCatching { NseFno.ensureIndexList(ctx, universe) }.getOrDefault(emptyList())
                val fno = Store.fno(ctx)
                val fnoSyms = fno?.items?.values?.filter { !it.isIndex || it.symbol == "NIFTY" || it.symbol == "BANKNIFTY" }
                    ?.map { it.symbol }.orEmpty()
                val stockUniverse = indexSyms.ifEmpty { Store.allManual(ctx).filter { !com.bws.trader.core.isIndexSymbol(it) } }
                val all = (stockUniverse + fnoSyms).distinct()
                if (all.isEmpty()) return "Scanner: no stock list yet (NSE download failed). Try again on Wi-Fi."

                val candles = ConcurrentHashMap<String, List<Candle>>()
                val pool = Executors.newFixedThreadPool(8)
                try {
                    all.map { s -> pool.submit(Runnable { runCatching { candles[s] = Yahoo.quote(s, now).candles } }) }.forEach { it.get() }
                } finally {
                    pool.shutdown()
                }
                candles.forEach { (s, c) -> if (c.size > 200) Runner.candleCache[s] = c }

                // The candle that closed at this slot's start should be in the data now. If the data source hasn't
                // published it yet, this scan gets one retry at the next check, instead of waiting for the next slot.
                val mod = minuteOfDay(now)
                val inSlot = Market.isTradingDay(now) && mod >= Market.OPEN + 15 && mod < Market.CLOSE
                val slotStart = localDate(now).atStartOfDay(IST).toEpochSecond() +
                    (Market.OPEN + ((mod - Market.OPEN) / 15) * 15).toLong() * 60
                val newest = candles.values.maxOfOrNull { cs -> cs.lastOrNull()?.time ?: 0L } ?: 0L
                val missing = inSlot && newest < slotStart - 900
                val retried = Store.lastScanKey(ctx) == "$key-retry"

                val today = localDate(now)
                val stockSet = stockUniverse.toSet()
                val stocks = mutableListOf<ScanHit>()
                val options = mutableListOf<ScanHit>()
                for ((sym, c) in candles) {
                    val u = fno?.items?.get(sym)
                    val hit = Scanner.buyHit(sym, c, isFno = u != null) ?: continue
                    if (sym in stockSet && u?.isIndex != true) stocks += hit
                    if (u != null) {
                        val ce = ContractPicker.pick(u, sym, "OPT", "LONG", hit.close, Pricing.historicalVolFor(sym, c), today)
                        options += if (ce != null) hit.copy(optLabel = contractLabel(sym, ce),
                            optPremium = Pricing.optionPrice(ce, hit.close, now), lotSize = u.lotSize) else hit
                    }
                }
                // List 7: today's top gainers, losers and most active (highest traded value) among the scanned stocks,
                // plus an Options tab: the F&O names among them with a suggested CE (rising) or PE (falling).
                val mv = com.bws.trader.core.Movers.compute(candles, now, skip = { com.bws.trader.core.isIndexSymbol(it) })
                val moverOpts = (mv.gainers + mv.losers + mv.active).distinctBy { it.symbol }.mapNotNull { r ->
                    val u = fno?.items?.get(r.symbol) ?: return@mapNotNull null
                    val c = candles[r.symbol] ?: return@mapNotNull null
                    val ct = ContractPicker.pick(u, r.symbol, "OPT", if (r.pct >= 0) "LONG" else "SHORT", r.last,
                        Pricing.historicalVolFor(r.symbol, c), today) ?: return@mapNotNull null
                    r.copy(optLabel = contractLabel(r.symbol, ct), optPremium = Pricing.optionPrice(ct, r.last, now), lot = u.lotSize)
                }.sortedByDescending { kotlin.math.abs(it.pct) }
                Store.saveMovers(ctx, com.bws.trader.core.MoversResult(mv.time, mv.gainers, mv.losers, mv.active, moverOpts))

                val order = compareBy<ScanHit>({ if (it.action == "BUY NOW") 0 else 1 }, { -it.signalTime }, { it.symbol })
                val universeName = names[universe] ?: universe
                Store.saveScanResult(ctx, Store.ScanResult(now, candles.size,
                    if (indexSyms.isEmpty()) "your lists + F&O" else "$universeName + F&O",
                    stocks.sortedWith(order), options.sortedWith(order)))
                // Missing the newest candle: leave one retry open, so the next check scans again.
                Store.setLastScanKey(ctx, if (missing && !retried) "$key-retry" else key)
                return "Scanned ${candles.size} stocks: ${stocks.size} stock BUYs, ${options.size} F&O BUYs"
            } finally {
                scanning = false
            }
        }
    }
}

object Notifier {
    private const val CHANNEL = "bws_alerts"
    private var id = 1000

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Signals and paper trades", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    @SuppressLint("MissingPermission")
    fun send(ctx: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val pi = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id++, n)
    }
}

/** Runs about every 15 minutes in the background (Android decides the exact time). */
class TradeWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val now = Instant.now().epochSecond
        val mod = minuteOfDay(now)
        // NSE 9:15-3:30 and MCX 9:00-11:30 PM (plus a few minutes for the 11:15 PM square-off).
        if (!Market.isTradingDay(now) || mod < 9 * 60 || mod > 23 * 60 + 45) return Result.success()
        return try {
            // Scan first: in whole-market mode the trading pass uses the scanner's fresh candles.
            runCatching { AutoLists.scanIfDue(applicationContext) }
            Runner.runCycle(applicationContext)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<TradeWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("bws_trader", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
