package com.bws.trader.core

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * An open paper position. side = LONG/SHORT for shares and futures; options are always bought (LONG).
 * sl / tp are levels on the UNDERLYING price (for shares they are the share price itself).
 */
data class Position(
    val symbol: String, val side: String, val qty: Int, val entry: Double,
    val sl: Double, val tp: Double, val entryTime: Long, val barTime: Long, val source: String,
    val product: String = "EQ", val lotSize: Int = 1, val optType: String = "", val strike: Double = 0.0,
    val expiry: String = "", val sigma: Double = 0.0, val spotEntry: Double = 0.0,
    val trailing: Boolean = false,      // stop follows the price (no fixed target)
    val swing: Boolean = false,         // shares held overnight on daily signals (no 3:15 square-off)
) {
    /** True once a trailing stop has moved past the entry (an exit there locks in profit). */
    val stopInProfit: Boolean get() = trailing && (if (spotSide == "LONG") sl > spotEntry else sl < spotEntry)
    /** Direction on the underlying: a bought CE profits when the stock rises, a bought PE when it falls. */
    val spotSide: String get() = if (product == "OPT") (if (optType == "CE") "LONG" else "SHORT") else side
    val lots: Int get() = if (lotSize > 0) qty / lotSize else qty
    val contract: Contract get() = Contract(product, lotSize, optType, strike, expiry, sigma)
    val label: String get() = contractLabel(symbol, contract)
}

data class Trade(
    val symbol: String, val side: String, val qty: Int, val entryTime: Long, val entry: Double,
    val exitTime: Long, val exit: Double, val reason: String, val gross: Double, val costs: Double, val net: Double,
    val label: String = symbol, val product: String = "EQ",
)

/** One line in the Orders tab. side = BUY or SELL (what was sent to the virtual exchange). */
data class Order(
    val time: Long, val symbol: String, val side: String, val qty: Int, val price: Double, val tag: String,
    val label: String = symbol, val product: String = "EQ",
)

data class EngineConfig(
    val capital: Double = 1_000_000.0,
    val riskPct: Double = 1.0,
    val maxPositionPct: Double = 20.0,
    val maxPositions: Int = 5,
    val dailyLossPct: Double = 2.0,
    val allowShorts: Boolean = true,
    val autoTrade: Boolean = true,        // master switch for automatic paper trades
    val autoStocks: Boolean = true,       // ... for shares (intraday or swing)
    val autoFno: Boolean = true,          // ... for NSE futures and options
    val autoMcx: Boolean = true,          // ... for MCX commodities
    val tradeMarket: Boolean = false,     // auto-trade the whole scanned market, not only your lists 1, 4 and 5
    val tradeMovers: Boolean = true,     // also auto-trade today's top gainers, losers and most active stocks (list 7)
    val costPct: Double = 0.06,           // shares: round-trip charges % of turnover
    val slippagePct: Double = 0.05,       // shares: per side
    val noNewAfterMin: Int = 14 * 60 + 45,
    val squareOffMin: Int = 15 * 60 + 15,
    // F&O
    val fnoMode: String = "EQ",           // how F&O stocks are traded on signals: EQ, FUT or OPT
    val futMarginPct: Double = 20.0,      // approx. margin blocked per futures contract value
    val futCostPct: Double = 0.03,        // futures round-trip charges %
    val futSlippagePct: Double = 0.03,
    val mcxFutCostPct: Double = 0.02,     // MCX futures round-trip charges % (CTT, exchange, GST, stamp)
    val mcxFutSlippagePct: Double = 0.01, // liquid MCX futures fill tighter than stock futures
    val optBudgetPct: Double = 2.0,       // max premium per options trade, % of capital
    val optFlatCost: Double = 40.0,       // brokerage per options round trip (Rs)
    val optCostPct: Double = 0.1,         // other option charges % of premium turnover
    val optSlippagePct: Double = 0.5,     // per side, % of premium
    // Strategy version A-E (see Strategy.kt)
    val strategy: String = "A",
    val trailMult: Double = 2.5,          // trailing stop distance in ATRs
    // Swing mode: shares on daily candles, held for days (like the 5-year test)
    val swing: Boolean = false,
    val swingCostPct: Double = 0.25,      // delivery round-trip charges (STT both sides, exchange, GST, stamp, DP)
    val swingRsBars: Int = 63,            // ~3 months of daily candles for the strength check
)

/**
 * A paper LIMIT order waiting to fill: "buy at" (fills when the price drops to the limit) or "sell at"
 * (fills when the price rises to it). Cancelled at square-off if it never fills.
 */
data class PendingOrder(
    val id: Long, val symbol: String, val spotSide: String, val size: Int, val limit: Double,
    val contract: Contract, val atr: Double, val placedTime: Long, val label: String,
    val stopLoss: Double = Double.NaN, val target: Double = Double.NaN,   // your own levels (NaN = automatic)
)

class EngineState(
    var day: String = "",
    var dayPnl: Double = 0.0,
    val positions: MutableMap<String, Position> = linkedMapOf(),
    val trades: MutableList<Trade> = mutableListOf(),
    val orders: MutableList<Order> = mutableListOf(),
    val pending: MutableList<PendingOrder> = mutableListOf(),
) {
    val realized: Double get() = trades.sumOf { it.net }
}

private val expFmt = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH)

fun contractLabel(symbol: String, c: Contract): String {
    val exp = if (c.expiry.isNotEmpty()) LocalDate.parse(c.expiry).format(expFmt).uppercase() else ""
    val k = if (c.strike % 1.0 == 0.0) c.strike.toLong().toString() else c.strike.toString()
    return when (c.product) {
        "FUT" -> "$symbol $exp FUT"
        "OPT" -> "$symbol $exp $k ${c.optType}"
        else -> symbol
    }
}

/** Virtual-money trading. No real orders are ever placed. Share logic mirrors paper_trader.py. */
class PaperEngine(val cfg: EngineConfig, val rules: Rules = Rules(), val zone: ZoneId = IST) {
    /** Messages for notifications / snackbars produced during the last call. */
    val messages = mutableListOf<String>()
    var lastError: String? = null

    fun startDay(st: EngineState, now: Long) {
        val d = localDate(now, zone).toString()
        if (st.day != d) {
            st.day = d; st.dayPnl = 0.0
            st.pending.removeAll { localDate(it.placedTime, zone).toString() != d }   // day orders expire
        }
    }

    fun suggestedQty(price: Double, atr: Double): Int {
        val risk = rules.slMult * atr
        if (risk.isNaN() || risk <= 0 || price <= 0) return 0
        return floor(min(cfg.capital * cfg.riskPct / 100 / risk, cfg.capital * cfg.maxPositionPct / 100 / price)).toInt()
    }

    /** Lots for futures (risk-based) or options (premium budget). */
    fun suggestedLots(c: Contract, spot: Double, atr: Double, now: Long): Int = when (c.product) {
        "FUT" -> {
            val riskPerLot = rules.slMult * atr * c.lotSize
            if (riskPerLot.isNaN() || riskPerLot <= 0) 0 else floor(cfg.capital * cfg.riskPct / 100 / riskPerLot).toInt()
        }
        "OPT" -> {
            val prem = Pricing.optionPrice(c, spot, now)
            if (prem <= 0) 0 else floor(cfg.capital * cfg.optBudgetPct / 100 / (prem * c.lotSize)).toInt()
        }
        else -> suggestedQty(spot, atr)
    }

    /** Price of the instrument itself (share/future = underlying price, option = estimated premium). */
    fun markPrice(p: Position, spot: Double, now: Long): Double =
        if (p.product == "OPT") Pricing.optionPrice(p.contract, spot, now) else spot

    fun unrealized(p: Position, spot: Double?, now: Long): Double {
        if (spot == null || spot.isNaN()) return 0.0
        val m = markPrice(p, spot, now)
        return if (p.side == "LONG") (m - p.entry) * p.qty else (p.entry - m) * p.qty
    }

    private fun futSlip(sym: String) = if (Commodities.isCommodity(sym)) cfg.mcxFutSlippagePct else cfg.futSlippagePct

    fun marginUsed(p: Position): Double = when (p.product) {
        "FUT" -> p.entry * p.qty * cfg.futMarginPct / 100
        else -> p.entry * p.qty
    }

    fun available(st: EngineState): Double = cfg.capital + st.realized - st.positions.values.sumOf { marginUsed(it) }

    /**
     * Open a position. spotSide = LONG (bullish) or SHORT (bearish) on the underlying.
     * For options, a bullish view buys a CE and a bearish view buys a PE (contract must say which).
     * size = shares for EQ, lots for FUT/OPT (null = automatic).
     */
    fun open(
        st: EngineState, sym: String, spotSide: String, spot: Double, atr: Double, now: Long, barTime: Long,
        source: String, size: Int? = null, contract: Contract = Contract(), atLimit: Boolean = false,
        swing: Boolean = false,
        stopLoss: Double? = null, target: Double? = null,   // your own levels on the share / underlying price (null = automatic)
    ): Boolean {
        lastError = null
        val longSpot = if (contract.product == "OPT") contract.optType != "PE" else spotSide == "LONG"
        if (stopLoss != null && (stopLoss <= 0 || (longSpot && stopLoss >= spot) || (!longSpot && stopLoss <= spot))) {
            lastError = "Stop-loss must be ${if (longSpot) "below" else "above"} the price (${fmt(spot)})"; return false
        }
        if (target != null && ((longSpot && target <= spot) || (!longSpot && target >= spot))) {
            lastError = "Target must be ${if (longSpot) "above" else "below"} the price (${fmt(spot)})"; return false
        }
        val slipMul = if (atLimit) 0.0 else 1.0   // a limit order fills at its price, no slippage
        val risk = rules.slMult * atr
        val rr = Strategy.rr(cfg.strategy, rules.rr)     // G / H: quick target at half the risk
        if (risk.isNaN() || risk <= 0) { lastError = "Not enough price history"; return false }
        if (sym in st.positions) { lastError = "Already holding $sym"; return false }
        val c = contract
        var p: Position
        when (c.product) {
            "EQ" -> {
                val qty = size ?: suggestedQty(spot, atr)
                if (qty < 1) { lastError = "Quantity too small"; return false }
                val slip = spot * cfg.slippagePct / 100 * slipMul
                val entry = r2(if (spotSide == "LONG") spot + slip else spot - slip)
                val sl = r2(if (spotSide == "LONG") entry - risk else entry + risk)
                val tp = r2(if (spotSide == "LONG") entry + rr * risk else entry - rr * risk)
                p = Position(sym, spotSide, qty, entry, sl, tp, now, barTime, source, spotEntry = spot)
            }
            "FUT" -> {
                val lots = size ?: suggestedLots(c, spot, atr, now)
                if (lots < 1) { lastError = "1 lot is more than your risk limit"; return false }
                val qty = lots * c.lotSize
                val slip = spot * futSlip(sym) / 100 * slipMul
                val entry = r2(if (spotSide == "LONG") spot + slip else spot - slip)
                if (entry * qty * cfg.futMarginPct / 100 > available(st)) { lastError = "Not enough virtual margin"; return false }
                p = Position(sym, spotSide, qty, entry,
                    r2(if (spotSide == "LONG") spot - risk else spot + risk),
                    r2(if (spotSide == "LONG") spot + rr * risk else spot - rr * risk),
                    now, barTime, source, "FUT", c.lotSize, expiry = c.expiry, spotEntry = spot)
            }
            "OPT" -> {
                val prem = Pricing.optionPrice(c, spot, now)
                if (prem < 0.1) { lastError = "Option premium too small to trade"; return false }
                val lots = size ?: suggestedLots(c, spot, atr, now)
                if (lots < 1) { lastError = "1 lot costs more than your option budget"; return false }
                val qty = lots * c.lotSize
                val entry = Pricing.round05(prem * (1 + cfg.optSlippagePct / 100 * slipMul))
                if (entry * qty > available(st)) { lastError = "Not enough virtual funds"; return false }
                val bull = c.optType == "CE"
                p = Position(sym, "LONG", qty, entry,
                    r2(if (bull) spot - risk else spot + risk),
                    r2(if (bull) spot + rr * risk else spot - rr * risk),
                    now, barTime, source, "OPT", c.lotSize, c.optType, c.strike, c.expiry, c.sigma, spot)
            }
            else -> { lastError = "Unknown product"; return false }
        }
        // In swing mode every share position (signal, manual or limit fill) is held overnight on daily candles.
        if ((swing || cfg.swing) && p.product == "EQ") p = p.copy(swing = true)
        if (stopLoss != null) p = p.copy(sl = r2(stopLoss))
        if (target != null) p = p.copy(tp = r2(target))
        if (Strategy.usesTrailing(cfg.strategy) && target == null) {   // your own target replaces the trailing stop
            // No fixed target: a far-away finite level (JSON can't store infinity) and a stop that trails each candle.
            p = p.copy(trailing = true, tp = if (p.spotSide == "LONG") FAR else -FAR)
        }
        st.positions[sym] = p
        st.orders.add(Order(now, sym, if (p.side == "LONG") "BUY" else "SELL", p.qty, p.entry, source, p.label, p.product))
        val lotTxt = if (p.product == "EQ") "x${p.qty}" else "${p.lots} lot (${p.qty})"
        messages.add("${if (p.side == "LONG") "BUY" else "SELL"} ${p.label} $lotTxt @ ${fmt(p.entry)}  SL ${fmt(p.sl)}  " +
            if (p.trailing) "trailing stop" else "TGT ${fmt(p.tp)}")
        return true
    }

    /**
     * Change the stop-loss and/or target of an open position. Levels are on the share or underlying price and are
     * checked against the price now, as when the order is placed. Null keeps the current level. A target turns off
     * a trailing stop, as it does when the order is placed.
     */
    fun setStops(st: EngineState, sym: String, spot: Double, stopLoss: Double?, target: Double?): Boolean {
        lastError = null
        val p = st.positions[sym] ?: run { lastError = "No open position in $sym"; return false }
        val longSpot = p.spotSide == "LONG"
        if (stopLoss != null && (stopLoss <= 0 || (longSpot && stopLoss >= spot) || (!longSpot && stopLoss <= spot))) {
            lastError = "Stop-loss must be ${if (longSpot) "below" else "above"} the price (${fmt(spot)})"; return false
        }
        if (target != null && ((longSpot && target <= spot) || (!longSpot && target >= spot))) {
            lastError = "Target must be ${if (longSpot) "above" else "below"} the price (${fmt(spot)})"; return false
        }
        var q = p
        if (stopLoss != null) q = q.copy(sl = r2(stopLoss))
        if (target != null) q = q.copy(tp = r2(target), trailing = false)
        st.positions[sym] = q
        messages.add("Stops for ${q.label}: SL ${fmt(q.sl)}  " + if (q.trailing) "trailing stop" else "TGT ${fmt(q.tp)}")
        return true
    }

    /** Queue a paper limit order. Returns a message for the user. */
    fun placeLimit(st: EngineState, sym: String, spotSide: String, limit: Double, size: Int, contract: Contract,
                   atr: Double, now: Long, stopLoss: Double? = null, target: Double? = null): String {
        if (sym in st.positions) return "You already hold $sym. Exit it first."
        if (st.pending.any { it.symbol == sym }) return "There's already an open order for $sym. Cancel it first."
        if (limit <= 0 || size < 1) return "Enter a valid price and quantity"
        val label = contractLabel(sym, contract)
        val longSpot = if (contract.product == "OPT") contract.optType != "PE" else spotSide == "LONG"
        if (stopLoss != null && ((longSpot && stopLoss >= limit) || (!longSpot && stopLoss <= limit)))
            return "Stop-loss must be ${if (longSpot) "below" else "above"} your limit price (${fmt(limit)})"
        if (target != null && ((longSpot && target <= limit) || (!longSpot && target >= limit)))
            return "Target must be ${if (longSpot) "above" else "below"} your limit price (${fmt(limit)})"
        st.pending.add(PendingOrder(now * 1000 + st.pending.size, sym, spotSide, size, r2(limit), contract, atr, now, label,
            stopLoss ?: Double.NaN, target ?: Double.NaN))
        val verb = if (contract.product == "OPT" || spotSide == "LONG") "BUY" else "SELL"
        return "$verb $label limit placed at ${fmt(limit)} (on the ${if (contract.product == "EQ") "share" else "underlying"} price). " +
            "It fills only if the price reaches it today."
    }

    /**
     * Fill pending limit orders whose level was reached. low/high = the price range since the order was placed
     * (latest price, or a closed candle's low/high). only = symbols whose market is open now.
     */
    fun checkPending(st: EngineState, range: (String) -> Pair<Double, Double>?, now: Long, barTime: (String) -> Long, only: (String) -> Boolean) {
        for (o in st.pending.toList()) {
            if (!only(o.symbol)) continue
            val (low, high) = range(o.symbol) ?: continue
            val hit = if (o.spotSide == "LONG") low <= o.limit else high >= o.limit
            if (!hit) continue
            st.pending.remove(o)
            if (o.symbol in st.positions) continue
            val ok = open(st, o.symbol, o.spotSide, o.limit, o.atr, now, barTime(o.symbol), "limit", o.size, o.contract, atLimit = true,
                stopLoss = o.stopLoss.takeIf { !it.isNaN() }, target = o.target.takeIf { !it.isNaN() })
            if (!ok) messages.add("Limit order for ${o.label} not filled: ${lastError ?: "rejected"}")
        }
    }

    /** Cancel open limit orders (only = these symbols), e.g. at square-off. */
    fun cancelPending(st: EngineState, only: (String) -> Boolean, reason: String) {
        val gone = st.pending.filter { only(it.symbol) }
        st.pending.removeAll(gone)
        gone.forEach { messages.add("Limit order for ${it.label} at ${fmt(it.limit)} cancelled ($reason)") }
    }

    /** Close at an UNDERLYING price; converted to the instrument's own price here. */
    fun close(st: EngineState, sym: String, spot: Double, now: Long, reason: String) {
        val p = st.positions.remove(sym) ?: return
        val exit: Double
        val costs: Double
        when (p.product) {
            "OPT" -> {
                exit = Pricing.round05(markPrice(p, spot, now) * (1 - cfg.optSlippagePct / 100))
                costs = r2(cfg.optFlatCost + (p.entry + exit) * p.qty * cfg.optCostPct / 100)
            }
            "FUT" -> {
                val slip = spot * futSlip(sym) / 100
                exit = r2(if (p.side == "LONG") spot - slip else spot + slip)
                val costPct = if (Commodities.isCommodity(sym)) cfg.mcxFutCostPct else cfg.futCostPct
                costs = r2((p.entry + exit) * p.qty * costPct / 200)
            }
            else -> {
                val slip = spot * cfg.slippagePct / 100
                exit = r2(if (p.side == "LONG") spot - slip else spot + slip)
                // Delivery charges only if the shares were held overnight; sold the same day = intraday charges (as at brokers).
                val heldOvernight = p.swing && localDate(now, zone) != localDate(p.entryTime, zone)
                costs = r2((p.entry + exit) * p.qty * (if (heldOvernight) cfg.swingCostPct else cfg.costPct) / 200)
            }
        }
        val gross = if (p.side == "LONG") (exit - p.entry) * p.qty else (p.entry - exit) * p.qty
        val net = r2(gross - costs)
        st.dayPnl = r2(st.dayPnl + net)
        st.trades.add(Trade(sym, p.side, p.qty, p.entryTime, p.entry, now, exit, reason, r2(gross), costs, net, p.label, p.product))
        st.orders.add(Order(now, sym, if (p.side == "LONG") "SELL" else "BUY", p.qty, exit, reason, p.label, p.product))
        messages.add("EXIT ${p.label} @ ${fmt(exit)} ($reason)  P&L ${fmt(net)}")
    }

    /**
     * One decision cycle on the latest closed candle of every symbol.
     * contractFor(symbol, spotSide, spot, now) says what to trade (null = don't trade this symbol).
     */
    fun processBar(
        st: EngineState, data: Map<String, List<Candle>>, now: Long,
        allow: (String, String) -> Boolean = { _, _ -> true },
        contractFor: (String, String, Double, Long) -> Contract? = { _, _, _, _ -> Contract() },
    ) {
        startDay(st, now)
        val mod = minuteOfDay(now, zone)
        val today = localDate(now, zone)
        val lossHit = st.dayPnl <= -cfg.capital * cfg.dailyLossPct / 100
        for ((sym, candles) in data) {
            if (candles.size <= rules.long) continue
            if (st.positions[sym]?.swing == true) continue   // swing positions are managed on daily candles
            val a = Indicators.analyze(candles, rules, true, zone)
            val bar = candles.last()
            if (localDate(bar.time, zone) != today) continue

            st.positions[sym]?.let { p ->
                val pDay = localDate(p.barTime, zone)
                if (pDay < today) {
                    val px = candles.lastOrNull { localDate(it.time, zone) == pDay }?.close ?: p.spotEntry
                    close(st, sym, px, now, "missed 3:15 square-off")
                }
            }
            st.positions[sym]?.let { p ->
                if (bar.time > p.barTime) {
                    val stopWhy = if (p.stopInProfit) "trailing stop" else "stop-loss"
                    if (p.spotSide == "LONG") {
                        if (bar.low <= p.sl) close(st, sym, min(bar.open, p.sl), now, stopWhy)
                        else if (bar.high >= p.tp) close(st, sym, max(bar.open, p.tp), now, "target")
                    } else {
                        if (bar.high >= p.sl) close(st, sym, max(bar.open, p.sl), now, stopWhy)
                        else if (bar.low <= p.tp) close(st, sym, min(bar.open, p.tp), now, "target")
                    }
                }
            }
            val (buyEv, sellEv) = Indicators.lastEvents(a.state)
            st.positions[sym]?.let { p ->
                if ((p.spotSide == "LONG" && sellEv) || (p.spotSide == "SHORT" && buyEv)) close(st, sym, bar.close, now, "opposite signal")
            }
            // Trailing stop: after this candle, move the stop toward the price (never away).
            st.positions[sym]?.let { p ->
                val atrNow = a.atr.last()
                if (p.trailing && !atrNow.isNaN() && bar.time > p.barTime) {
                    val ns = if (p.spotSide == "LONG") max(p.sl, bar.close - cfg.trailMult * atrNow)
                    else min(p.sl, bar.close + cfg.trailMult * atrNow)
                    if (ns != p.sl) st.positions[sym] = p.copy(sl = r2(ns))
                }
            }
            val canOpen = cfg.autoTrade && mod < cfg.noNewAfterMin && !lossHit &&
                sym !in st.positions && st.positions.size < cfg.maxPositions
            if (!canOpen || !(buyEv || sellEv)) continue
            val side = if (buyEv) "LONG" else "SHORT"
            val c = contractFor(sym, side, bar.close, now) ?: continue
            if (!autoAllowed(sym, c.product)) continue      // the Stocks / F&O / MCX auto switches
            // Shorting shares needs allowShorts; futures shorts too; a bearish option trade is a bought PE (allowed).
            if (side == "SHORT" && c.product != "OPT" && !cfg.allowShorts) continue
            if (!allow(sym, side)) continue                 // strategy filter (trend / strength)
            open(st, sym, side, bar.close, a.atr.last(), now, bar.time, "signal", null, c)
        }
    }

    /**
     * Between candles: close positions whose LIVE underlying price has crossed the stop-loss or target.
     * Fills at the live price (which can be worse than the level after a jump).
     */
    fun checkLive(st: EngineState, prices: Map<String, Double>, now: Long) {
        for (p in st.positions.values.toList()) {
            val spot = prices[p.symbol] ?: continue
            if (spot.isNaN() || spot <= 0) continue
            val long = p.spotSide == "LONG"
            when {
                long && spot <= p.sl || !long && spot >= p.sl ->
                    close(st, p.symbol, spot, now, if (p.stopInProfit) "trailing stop (live)" else "stop-loss (live)")
                long && spot >= p.tp || !long && spot <= p.tp -> close(st, p.symbol, spot, now, "target (live)")
            }
        }
    }

    /**
     * Swing mode, run once each trading morning after the open with DAILY candles of completed days.
     * A BUY on the last completed day buys the shares at today's price (≈ the open); a SELL exits;
     * the trailing stop (if the strategy uses one) moves to 2.5× daily ATR below the last close.
     * Stops are also checked live during the day by checkLive. Long only (shares can't be held short overnight).
     */
    fun processDaily(
        st: EngineState, daily: Map<String, List<Candle>>, bench: List<Candle>?, price: (String) -> Double?, now: Long,
    ) {
        startDay(st, now)
        val lossHit = st.dayPnl <= -cfg.capital * cfg.dailyLossPct / 100
        for ((sym, c) in daily) {
            if (c.size <= rules.long) continue
            val a = Indicators.analyze(c, rules, false, zone)
            val (buyEv, sellEv) = Indicators.lastEvents(a.state)
            val atr = a.atr.last()
            val last = c.last()
            val px = price(sym) ?: continue
            val p = st.positions[sym]
            if (p != null) {
                if (!p.swing) continue
                if (sellEv) { close(st, sym, px, now, "sell signal (daily)"); continue }
                if (p.trailing && !atr.isNaN()) {
                    val ns = max(p.sl, last.close - cfg.trailMult * atr)
                    if (ns != p.sl) st.positions[sym] = p.copy(sl = r2(ns))
                }
                continue
            }
            if (!cfg.swing) continue                       // swing mode off: only manage the swing positions still held
            if (!buyEv || lossHit || !autoAllowed(sym, "EQ") || st.positions.size >= cfg.maxPositions) continue
            if (Strategy.blockReason(cfg.strategy, c, if (sym == "NIFTY") null else bench, "LONG", rules, cfg.swingRsBars, daily = true) != null) continue
            open(st, sym, "LONG", px, atr, now, last.time, "swing signal", null, Contract(), swing = true)
        }
    }

    /** Whether automatic trading is switched on for this kind of trade. Manual trades are never blocked. */
    fun autoAllowed(sym: String, product: String) = cfg.autoTrade && when {
        Commodities.isCommodity(sym) -> cfg.autoMcx
        product == "EQ" -> cfg.autoStocks
        else -> cfg.autoFno
    }

    /** Square off open positions (only = limit to these symbols, e.g. NSE ones at 3:15 PM, MCX ones at 11:15 PM). */
    fun squareOffAll(st: EngineState, lastPrice: (String) -> Double?, now: Long, only: Set<String>? = null) {
        for (sym in st.positions.keys.toList()) {
            if (only != null && sym !in only) continue
            if (st.positions[sym]?.swing == true) continue         // swing positions are held overnight
            close(st, sym, lastPrice(sym) ?: st.positions.getValue(sym).spotEntry, now,
                if (minuteOfDay(now, zone) >= 23 * 60) "11:15 PM square-off" else "3:15 square-off")
        }
    }

    companion object {
        const val FAR = 1e12                         // "no target" level for trailing positions
        fun r2(x: Double) = Math.round(x * 100) / 100.0
        fun fmt(x: Double) = String.format(Locale.US, "%,.2f", x)
    }
}
