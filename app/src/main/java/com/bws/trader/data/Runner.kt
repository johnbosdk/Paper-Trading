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
import com.bws.trader.core.ContractPicker
import com.bws.trader.core.IST
import com.bws.trader.core.Indicators
import com.bws.trader.core.PaperEngine
import com.bws.trader.core.Pricing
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
}

/** Fetch prices -> signals -> paper trades -> notifications. Used by the app and the background worker. */
object Runner {
    /** Last downloaded candles, kept in memory for charts. */
    val candleCache = ConcurrentHashMap<String, List<Candle>>()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    @Synchronized
    fun runCycle(ctx: Context): String {
        val now = Instant.now().epochSecond
        // Watchlist plus anything held, so stop-losses are watched even after a stock leaves the watchlist.
        val held = synchronized(Store.lock) { Store.state(ctx).positions.keys.toList() }
        val symbols = (Store.watchlist(ctx) + held).distinct()
        val quotes = ConcurrentHashMap<String, Quote>()
        val pool = Executors.newFixedThreadPool(6)
        try {
            symbols.map { s ->
                pool.submit(Runnable {
                    try { quotes[s] = Yahoo.quote(s, now) } catch (_: Exception) { }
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

        val rules = Rules()
        val data = quotes.mapValues { it.value.candles }.filterValues { it.size > rules.long }
        data.forEach { (s, c) -> candleCache[s] = c }
        val rows = data.map { (s, c) -> Indicators.snapshot(s, c, rules) }
        val ltp = quotes.mapValues { it.value.ltp }

        val alerts = mutableListOf<Pair<String, String>>()
        synchronized(Store.lock) {
            Store.saveLtp(ctx, ltp)
            Store.saveSignals(ctx, rows)
            val st = Store.state(ctx)
            val cfg = Store.config(ctx)
            val engine = PaperEngine(cfg, rules)
            engine.startDay(st, now)
            val newest = rows.maxOfOrNull { it.barTime } ?: 0L
            val mod = minuteOfDay(now)
            val today = localDate(now)
            if (Market.isOpen(now) && newest > Store.lastBar(ctx) && localDate(newest) == today) {
                val fno = Store.fno(ctx)
                val sigmas = data.mapValues { Pricing.historicalVol(it.value) }
                engine.processBar(st, data, now) { sym, side, spot, t ->
                    val u = fno?.items?.get(sym)
                    val product = ContractPicker.autoProduct(u, sym, cfg.fnoMode)
                    ContractPicker.pick(u, sym, product, side, spot, sigmas[sym] ?: 0.25, localDate(t))
                }
                if (Store.notifySignals(ctx)) {
                    rows.filter { it.newSignal && it.barTime == newest }.forEach { r ->
                        alerts += (if (r.signal == 1) "BUY NOW" else "SELL NOW") + " · ${r.symbol}" to
                            "Price ${PaperEngine.fmt(r.close)}  SL ${PaperEngine.fmt(r.stop)}  TGT ${PaperEngine.fmt(r.target)}"
                    }
                }
                Store.setLastBar(ctx, newest)
            }
            // Live stop-loss / target between candles, using the latest traded price.
            if (Market.isOpen(now) && mod < cfg.squareOffMin && st.positions.isNotEmpty()) engine.checkLive(st, ltp, now)
            if (Market.isTradingDay(now) && mod >= cfg.squareOffMin && st.positions.isNotEmpty()) {
                engine.squareOffAll(st, { s -> ltp[s] ?: data[s]?.lastOrNull()?.close }, now)
            }
            if (Store.notifyTrades(ctx)) engine.messages.forEach { alerts += "Paper trade" to it }
            Store.saveState(ctx, st)
        }
        alerts.forEach { (t, b) -> Notifier.send(ctx, t, b) }
        val failed = symbols.size - quotes.size
        val msg = "Updated ${Instant.ofEpochSecond(now).atZone(IST).format(timeFmt)} · ${rows.size} stocks" +
            (if (failed > 0) " · $failed failed" else "")
        Store.setStatus(ctx, msg)
        return msg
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
        if (!Market.isTradingDay(now) || mod < Market.OPEN || mod > Market.CLOSE + 20) return Result.success()
        return try {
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
