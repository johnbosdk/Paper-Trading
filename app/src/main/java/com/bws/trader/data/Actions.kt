package com.bws.trader.data

import android.content.Context
import com.bws.trader.core.Contract
import com.bws.trader.core.ContractPicker
import com.bws.trader.core.IST
import com.bws.trader.core.Indicators
import com.bws.trader.core.PaperEngine
import com.bws.trader.core.Pricing
import com.bws.trader.core.SignalRow
import java.time.Instant
import java.time.LocalDate

/** Buttons in the app: manual paper orders and exits (no real money). */
object Actions {
    /** Latest signal row: from the last refresh, or computed from a chart opened outside the watchlist. */
    private fun rowFor(ctx: Context, symbol: String): SignalRow? =
        Store.signals(ctx).find { it.symbol == symbol }
            ?: Runner.candleCache[symbol]?.takeIf { it.size > 200 }?.let { Indicators.snapshot(symbol, it) }

    fun productName(p: String) = when (p) { "FUT" -> "futures"; "OPT" -> "options"; else -> "shares" }

    /** Volatility for option estimates, from the latest candles (25% if not loaded yet). */
    fun sigma(symbol: String): Double = Runner.candleCache[symbol]?.let { Pricing.historicalVolFor(symbol, it) } ?: 0.25

    /** The contract a BUY (LONG) or SELL (SHORT) tap would trade right now, or null with a reason. */
    fun contractFor(ctx: Context, symbol: String, spotSide: String, product: String, spot: Double): Pair<Contract?, String?> {
        val u = Store.fno(ctx)?.items?.get(symbol) ?: com.bws.trader.core.Commodities.underlying(symbol, spot, LocalDate.now(IST))
        if (product != "EQ" && u == null) return null to "F&O data for $symbol isn't loaded. Open the F&O tab and tap Update."
        val c = ContractPicker.pick(u, symbol, product, spotSide, spot, sigma(symbol), LocalDate.now(IST))
            ?: return null to (if (product == "EQ") "$symbol is an index. Trade it as futures or options." else "No upcoming expiry found for $symbol")
        return c to null
    }

    /** 14-day ATR from the daily candles loaded for swing mode, or null. */
    fun dailyAtr(symbol: String): Double? = Store.dailyCache[symbol]?.takeIf { it.size > 30 }
        ?.let { com.bws.trader.core.Indicators.analyze(it, com.bws.trader.core.Rules(), false).atr.last() }?.takeIf { !it.isNaN() && it > 0 }

    /** spotSide: LONG for a BUY tap, SHORT for a SELL tap. size = shares (EQ) or lots (FUT/OPT). */
    /** limit = "buy at" / "sell at" price on the share or underlying price (null = market order now). */
    fun order(ctx: Context, symbol: String, spotSide: String, size: Int, product: String, limit: Double? = null,
              stopLoss: Double? = null, target: Double? = null): String {
        val now = Instant.now().epochSecond
        synchronized(Store.lock) {
            val st = Store.state(ctx)
            val engine = PaperEngine(Store.config(ctx))
            engine.startDay(st, now)
            val isMcx = com.bws.trader.core.Commodities.isCommodity(symbol)
            val row = rowFor(ctx, symbol) ?: return "No price yet for $symbol. Open its chart or tap refresh first."
            val spot = Store.ltp(ctx)[symbol] ?: row.close
            val held = st.positions[symbol]
            if (held != null) {
                if (held.spotSide == spotSide) return "You already hold ${held.label}. Exit it first."
                engine.close(st, symbol, spot, now, "manual exit")
                Store.saveState(ctx, st)
                return engine.messages.firstOrNull() ?: "Exited ${held.label}"
            }
            if (isMcx && !(Market.isCommodityOpen(now) && com.bws.trader.core.minuteOfDay(now) < 23 * 60 + 15))
                return "MCX is closed. Commodity paper orders work 9 AM to 11:15 PM, Mon-Fri."
            if (!isMcx && !Market.isOpen(now)) return "Market is closed. Paper orders work 9:15 AM to 3:30 PM, Mon-Fri."
            if (row.atr.isNaN() || row.atr <= 0) return "Not enough price history for $symbol yet."
            val (c, why) = contractFor(ctx, symbol, spotSide, product, spot)
            if (c == null) return why ?: "Can't trade $symbol"
            // Swing mode: shares are held for days, so the stop uses the DAILY ATR (≈ 5× the 15-minute one if not loaded yet).
            val swingEq = engine.cfg.swing && c.product == "EQ"
            if (swingEq && spotSide == "SHORT") return "Swing mode is long only: shares can't be held short overnight. Use futures or options, or turn swing mode off."
            val atr = if (swingEq) dailyAtr(symbol) ?: row.atr * 5 else row.atr
            if (limit != null) {
                val msg = engine.placeLimit(st, symbol, spotSide, limit, size, c, atr, now, stopLoss, target)
                Store.saveState(ctx, st)
                return msg
            }
            val ok = engine.open(st, symbol, spotSide, spot, atr, now, row.barTime, "manual", size, c, stopLoss = stopLoss, target = target)
            if (!ok) return engine.lastError ?: "Order not placed"
            Store.saveState(ctx, st)
            return engine.messages.firstOrNull() ?: "Order placed"
        }
    }

    fun cancelOrder(ctx: Context, id: Long): String {
        synchronized(Store.lock) {
            val st = Store.state(ctx)
            val o = st.pending.firstOrNull { it.id == id } ?: return "Order already filled or cancelled"
            st.pending.remove(o)
            Store.saveState(ctx, st)
            return "Cancelled limit order for ${o.label} at ${PaperEngine.fmt(o.limit)}"
        }
    }

    fun exit(ctx: Context, symbol: String): String {
        val now = Instant.now().epochSecond
        synchronized(Store.lock) {
            val st = Store.state(ctx)
            val p = st.positions[symbol] ?: return "No open position in $symbol"
            val engine = PaperEngine(Store.config(ctx))
            engine.startDay(st, now)
            engine.close(st, symbol, Store.ltp(ctx)[symbol] ?: p.spotEntry, now, "manual exit")
            Store.saveState(ctx, st)
            return engine.messages.firstOrNull() ?: "Exited ${p.label}"
        }
    }

    /** Change an open position's stop-loss and/or target. Null keeps the current level. */
    fun setStops(ctx: Context, symbol: String, stopLoss: Double?, target: Double?): String {
        val now = Instant.now().epochSecond
        synchronized(Store.lock) {
            val st = Store.state(ctx)
            val p = st.positions[symbol] ?: return "No open position in $symbol"
            val engine = PaperEngine(Store.config(ctx))
            engine.startDay(st, now)
            val spot = Store.ltp(ctx)[symbol] ?: p.spotEntry
            if (!engine.setStops(st, symbol, spot, stopLoss, target)) return engine.lastError ?: "Stops not changed"
            Store.saveState(ctx, st)
            return engine.messages.lastOrNull() ?: "Stops updated"
        }
    }

    /** Close every open paper position at the latest price. */
    fun exitAll(ctx: Context): String {
        val now = Instant.now().epochSecond
        synchronized(Store.lock) {
            val st = Store.state(ctx)
            if (st.positions.isEmpty()) return "No open positions"
            val engine = PaperEngine(Store.config(ctx))
            engine.startDay(st, now)
            val n = st.positions.size
            val ltp = Store.ltp(ctx)
            st.positions.values.toList().forEach { p -> engine.close(st, p.symbol, ltp[p.symbol] ?: p.spotEntry, now, "manual exit (all)") }
            Store.saveState(ctx, st)
            return "Exited $n positions · P&L ${PaperEngine.fmt(st.trades.takeLast(n).sumOf { it.net })}"
        }
    }

    /** Default size for the order box: shares for EQ, lots for FUT/OPT (at least 1). */
    fun suggestedSize(ctx: Context, symbol: String, spotSide: String, product: String): Int {
        val row = rowFor(ctx, symbol) ?: return 1
        val spot = Store.ltp(ctx)[symbol] ?: row.close
        val engine = PaperEngine(Store.config(ctx))
        if (product == "EQ") return engine.suggestedQty(spot, if (engine.cfg.swing) dailyAtr(symbol) ?: row.atr * 5 else row.atr).coerceAtLeast(1)
        val c = contractFor(ctx, symbol, spotSide, product, spot).first ?: return 1
        return engine.suggestedLots(c, spot, row.atr, Instant.now().epochSecond).coerceAtLeast(1)
    }
}
