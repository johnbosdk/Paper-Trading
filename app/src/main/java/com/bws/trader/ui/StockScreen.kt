package com.bws.trader.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bws.trader.core.Candle
import com.bws.trader.core.Commodities
import com.bws.trader.core.Contract
import com.bws.trader.core.EngineConfig
import com.bws.trader.core.FnoUnderlying
import com.bws.trader.core.IST
import com.bws.trader.core.Indicators
import com.bws.trader.core.PaperEngine
import com.bws.trader.core.Position
import com.bws.trader.core.Pricing
import com.bws.trader.core.SignalRow
import com.bws.trader.core.contractLabel
import com.bws.trader.core.isIndexSymbol
import com.bws.trader.data.Runner
import com.bws.trader.data.Store
import com.bws.trader.data.Prices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
fun StockScreen(
    symbol: String, row: SignalRow?, ltp: Double?, position: Position?, fno: FnoUnderlying?, cfg: EngineConfig,
    snack: SnackbarHostState, initialProduct: String? = null,
    suggestedSize: (spotSide: String, product: String) -> Int,
    contractFor: (spotSide: String, product: String, spot: Double) -> Pair<Contract?, String?>,
    onBack: () -> Unit, onOrder: (spotSide: String, size: Int, product: String, limit: Double?, stopLoss: Double?, target: Double?) -> Unit,
    onExit: () -> Unit, inWatch: Boolean, onToggleWatch: () -> Unit,
    onCalibrate: (mcxPrice: Double, estimate: Double) -> String = { _, _ -> "" },
    calTick: Int = 0,
    initialOrderSide: String? = null,   // long-press "Buy" / "Sell" opens the order box straight away
) {
    val appCtx = LocalContext.current.applicationContext
    val candles by produceState(initialValue = Runner.candleCache[symbol], symbol, calTick) {
        if (value == null || calTick > 0) {
            value = withContext(Dispatchers.IO) {
                runCatching { Prices.quote(appCtx, symbol, Instant.now().epochSecond).candles }.getOrNull()
            }?.also { if (it.isNotEmpty()) Runner.candleCache[symbol] = it }
        }
    }
    val isIndex = fno?.isIndex == true || isIndexSymbol(symbol)
    val commodity = Commodities.get(symbol)
    // Swing mode: the daily-candle signal that the morning check uses (completed days only).
    val swingOn = cfg.swing && commodity == null && !isIndex
    val daily by produceState(initialValue = Store.dailyCache[symbol], symbol, swingOn) {
        if (swingOn && value == null) value = withContext(Dispatchers.IO) {
            runCatching {
                val now = Instant.now().epochSecond
                if (Store.dailyCache["NIFTY"] == null) Store.dailyCache["NIFTY"] = com.bws.trader.data.Yahoo.daily("NIFTY", now)
                com.bws.trader.data.Yahoo.daily(symbol, now)
            }.getOrNull()
        }?.also { if (it.isNotEmpty()) Store.dailyCache[symbol] = it }
    }
    var product by remember(symbol) {
        mutableStateOf(
            when {
                fno == null -> "EQ"
                initialProduct != null -> initialProduct
                isIndex || fno.isCommodity -> if (cfg.fnoMode == "EQ") "FUT" else cfg.fnoMode
                else -> cfg.fnoMode
            },
        )
    }
    var orderSide by remember(symbol) { mutableStateOf(initialOrderSide) }
    var calOpen by remember { mutableStateOf(false) }
    val sig = remember(row, candles) { row ?: candles?.takeIf { it.size > 200 }?.let { Indicators.snapshot(symbol, it) } }
    val price = ltp ?: sig?.close
    val chg = if (price != null && sig != null && sig.prevClose > 0) price - sig.prevClose else 0.0
    val pct = if (price != null && sig != null && sig.prevClose > 0) (price / sig.prevClose - 1) * 100 else 0.0
    val now = Instant.now().epochSecond
    val engine = remember(cfg) { PaperEngine(cfg) }

    val buyLabel = when (product) { "FUT" -> "BUY FUT"; "OPT" -> "BUY CE"; else -> "BUY" }
    val sellLabel = when (product) { "FUT" -> "SELL FUT"; "OPT" -> "BUY PE"; else -> "SELL" }
    val held = position?.spotSide

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { orderSide = "LONG" }, modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
                ) { Text(if (held == "SHORT") "EXIT ${position?.label?.substringAfter(' ') ?: ""}".trim() else buyLabel, maxLines = 1) }
                Button(
                    onClick = { orderSide = "SHORT" }, modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DownFill),
                ) { Text(if (held == "LONG") "EXIT ${position?.label?.substringAfter(' ') ?: ""}".trim() else sellLabel, maxLines = 1) }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                Column(Modifier.weight(1f)) {
                    Text(commodity?.let { "${it.symbol} · ${it.name}" } ?: symbol, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    if (commodity != null) Muted("MCX · ${commodity.unit} · lot ${commodity.lotText} · estimated ₹ price", 11)
                    else Muted("${if (isIndex) "INDEX" else "NSE"}${if (fno != null) " · F&O · lot ${fno.lotSize}" else ""} · signals on 15 min", 11)
                }
                TextButton(onClick = onToggleWatch) {
                    if (inWatch) Text("Remove", color = Down) else Text("+ Watchlist", color = Accent)
                }
            }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text((if (commodity != null) "₹ " else "") + money(price), fontSize = 30.sp, color = pnlColor(chg))
                if (commodity != null) {
                    Muted("Estimated from ${commodity.yahoo} × USD/INR. Tap Calibrate once to match the MCX price at your broker.", 11)
                    TextButton(onClick = { calOpen = true }) { Text("Calibrate to MCX price", color = Accent, fontSize = 13.sp) }
                }
                Muted("${signed(chg)} (${signed(pct)}%) today", 13)
                Spacer(Modifier.height(12.dp))
                val ctx = LocalContext.current
                var chartView by remember(symbol) { mutableStateOf("APP") }
                Segmented(listOf("APP" to "Signals chart", "TV" to "TradingView"), chartView) { chartView = it }
                Spacer(Modifier.height(8.dp))
                // Chart timeframe in minutes (the app's signals and auto trades stay on 15-minute candles).
                var tf by rememberSaveable { mutableStateOf(15) }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Muted("Min ", 12)
                    com.bws.trader.core.Timeframe.CHOICES.forEach { m ->
                        val sel = m == tf
                        Text(
                            "$m", fontSize = 13.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                            color = if (sel) Color.White else Accent,
                            modifier = Modifier.padding(end = 6.dp)
                                .background(if (sel) Accent else Accent.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                                .clickable { tf = m }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                // Chart candles (Upstox when linked, else Yahoo). The signals above keep their own 15-minute feed.
                val tfCandles by produceState<List<Candle>?>(initialValue = null, symbol, tf, calTick) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { Prices.candles(appCtx, symbol, Instant.now().epochSecond, tf) }.getOrNull() ?: emptyList()
                    }
                }
                // While the chart loads, the 15-minute view shows the candles the screen already has.
                val c = if (tf == 15) (tfCandles?.takeIf { it.isNotEmpty() } ?: candles) else tfCandles
                if (chartView == "TV") {
                    // Commodities open on the global chart (works without a TradingView account); MCX needs a sign-in.
                    var tvGlobal by remember(symbol) { mutableStateOf(true) }
                    if (commodity != null) {
                        Segmented(listOf("GLOBAL" to "Global chart (USD)", "MCX" to "MCX chart (sign-in)"),
                            if (tvGlobal) "GLOBAL" else "MCX") { tvGlobal = it == "GLOBAL" }
                        Spacer(Modifier.height(6.dp))
                        Muted(
                            if (tvGlobal) "${commodity.tvGlobal}: global ${commodity.name.lowercase()} price, the same move the app's ₹ estimate follows."
                            else "TradingView shows MCX charts only to signed-in users; otherwise it shows NIFTY. This chart is a separate " +
                                "browser, so sign in here once with email and password (\"Continue with Google\" is blocked by Google inside " +
                                "apps), then switch charts again. Or tap the button below to open it in the TradingView app, where you're " +
                                "already signed in.", 11,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    TradingViewChart(symbol, global = tvGlobal, interval = tf)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Muted("TradingView's own chart. Its Buy/Sell buttons are TradingView's, not this app's: use the app's BUY / SELL " +
                            "below for paper trades. Free accounts see delayed prices with no bid/ask spread.", 11)
                    }
                    TextButton(onClick = { runCatching { openInTradingView(ctx, symbol, global = commodity != null && tvGlobal) } }) {
                        Text(if (commodity != null && !tvGlobal) "Open the MCX chart in the TradingView app"
                            else "Open in TradingView app (add the BWS indicator there)", color = Accent, fontSize = 13.sp)
                    }
                } else if (c == null || c.size < 30) {
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        Muted(if (c == null) "Loading chart…" else "Not enough data for a chart", 13)
                    }
                } else {
                    val ema = remember(c) { Indicators.ema(DoubleArray(c.size) { c[it].close }, 20).toList() }
                    val m = remember(c) { if (c.size > 200) Indicators.marks(Indicators.analyze(c).state) else null }
                    val n = min(60, c.size)
                    CandleChart(c.takeLast(n), ema.takeLast(n), m?.event?.takeLast(n), m?.regime?.takeLast(n))
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Chip("▲ BUY", Up); Chip("▼ SELL", Down); Chip("▬ HOLD", Up); Chip("▬ STAY OUT", Down)
                    }
                    Muted("Last $n candles of $tf min · blue line = 20 EMA" + (if (tf != 15) " · the Signal below and auto trades use 15 min" else ""), 11)
                }
                val action = remember(candles, sig) {
                    candles?.takeIf { it.size > 200 }?.let { Indicators.marks(Indicators.analyze(it).state).action }
                        ?: sig?.action?.takeIf { it.isNotEmpty() }
                }
                Section("Signal") { ActionChip(action ?: when (sig?.signal) { 1 -> "BUY NOW"; -1 -> "SELL NOW"; 0 -> "WAIT"; else -> "NO DATA" }) }
                Muted(
                    when (action) {
                        "BUY NOW" -> "A buy signal just fired on the last closed candle."
                        "HOLD" -> "Bought on an earlier BUY signal: hold until a SELL signal, stop-loss or target."
                        "SELL NOW" -> "A sell signal just fired: exit longs (or short / buy PE)."
                        "STAY OUT" -> "Last signal was SELL: stay out of longs until the next BUY."
                        else -> "No clear signal yet."
                    }, 12,
                )
                if (sig != null) {
                    Detail("Bull / bear points", "${sig.bull} / ${sig.bear}  (4 needed)")
                    Detail("RSI", "%.1f".format(sig.rsi))
                    Detail(if (sig.signal == -1) "Stop-loss (short)" else "Stop-loss", money(sig.stop))
                    Detail("Target", money(sig.target))
                    Detail("Volume spike", if (sig.volSpike) "Yes" else "No")
                    Detail("As of candle", hhmm(sig.barTime))
                    val c2 = candles
                    if (cfg.strategy != "A" && c2 != null) {
                        val side = if (sig.isShortPlan) "SHORT" else "LONG"
                        val bench = if (commodity != null || symbol == "NIFTY") null else Runner.candleCache["NIFTY"]
                        val why = remember(c2, cfg.strategy, side) { com.bws.trader.core.Strategy.blockReason(cfg.strategy, c2, bench, side, high52 = Runner.high52[symbol]) }
                        Detail("Strategy ${cfg.strategy} check", if (why == null) "auto-trade allowed" else "blocked: $why")
                    }
                    if (cfg.strategy == "G" || cfg.strategy == "H") {
                        val risk = kotlin.math.abs(sig.entry - sig.stop)
                        Detail("Quick target (${cfg.strategy})", money(if (sig.isShortPlan) sig.entry - 0.5 * risk else sig.entry + 0.5 * risk))
                    }
                    val d2 = daily
                    if (swingOn && d2 != null && d2.size > 200) {
                        val swingInfo = remember(d2, cfg.strategy) {
                            val a = com.bws.trader.core.Indicators.analyze(d2, com.bws.trader.core.Rules(), false)
                            val act = com.bws.trader.core.Indicators.marks(a.state).action
                            val why = com.bws.trader.core.Strategy.blockReason(cfg.strategy, d2, Store.dailyCache["NIFTY"], "LONG",
                                com.bws.trader.core.Rules(), 63, daily = true)
                            val stop = d2.last().close - (if (com.bws.trader.core.Strategy.usesTrailing(cfg.strategy)) 2.5 else 1.5) * a.atr.last()
                            Triple(act, why, stop)
                        }
                        Detail("Swing (daily) signal", swingInfo.first)
                        Detail("Swing strategy ${cfg.strategy}", if (swingInfo.second == null) "a daily BUY would be taken" else "blocked: ${swingInfo.second}")
                        Detail("Swing stop (from last daily close)", money(swingInfo.third))
                    } else if (swingOn) {
                        Muted("Swing mode: loading daily candles…", 11)
                    }
                } else {
                    Muted("No signal yet. Add to watchlist and refresh.", 12)
                }
                if (sig != null && !sig.entry.isNaN()) TradePlan(sig, commodity?.lotUnits ?: fno?.lotSize, commodity != null)

                if (fno != null) {
                    Section("Trade as") {}
                    Segmented(listOf("EQ" to "Shares", "FUT" to "Futures", "OPT" to "Options"), product,
                        enabled = { it != "EQ" || !(isIndex || fno.isCommodity) }) { product = it }
                    Spacer(Modifier.height(8.dp))
                    if (price != null) ContractInfo(product, price, fno, cfg, contractFor, now)
                    if (fno.chain.isNotEmpty() && price != null) OptionChain(symbol, fno, price, candles, now)
                }

                if (position != null) {
                    Section("Your paper position") {
                        val pnl = engine.unrealized(position, price, now)
                        Text(signed(pnl), color = pnlColor(pnl))
                    }
                    Detail("Contract", position.label)
                    Detail("Side / qty", "${position.side} ${position.qty}${if (position.product != "EQ") " (${position.lots} lot)" else ""}")
                    Detail("Average price", money(position.entry))
                    if (price != null && position.product == "OPT") Detail("Premium now (est.)", money(engine.markPrice(position, price, now)))
                    Detail(if (position.product == "EQ") "Stop-loss / target" else "Stock SL / target",
                        if (position.trailing) "${money(position.sl)} / trailing (no fixed target)" else "${money(position.sl)} / ${money(position.tp)}")
                    TextButton(onClick = onExit) { Text("Exit position", color = Down) }
                }
                Spacer(Modifier.height(16.dp))
                Muted("Paper trading only. Not investment advice.", 11)
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (calOpen && commodity != null) {
        var txt by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { calOpen = false },
            title = { Text("Calibrate ${commodity.symbol}") },
            text = {
                Column {
                    Text("Enter the current MCX price from your broker app (${commodity.unit}).", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = txt, onValueChange = { v -> txt = v.filter { it.isDigit() || it == '.' }; msg = null },
                        label = { Text("MCX price") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    Spacer(Modifier.height(6.dp))
                    Muted("App estimate now: ₹ ${money(price)}", 12)
                    msg?.let { Text(it, color = Down, fontSize = 12.sp) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = txt.toDoubleOrNull()
                    if (v == null || price == null) msg = "Enter a price"
                    else {
                        val r = onCalibrate(v, price)
                        if (r.contains("now match")) calOpen = false else msg = r
                    }
                }) { Text("Save", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { calOpen = false }) { Text("Cancel") } },
        )
    }

    orderSide?.let { side ->
        val closing = position != null && position.spotSide != side
        val (contract, why) = remember(side, product, price) {
            if (closing || price == null) null to null else contractFor(side, product, price)
        }
        var sizeText by remember(side, product) {
            mutableStateOf((if (closing) position!!.qty else suggestedSize(side, product)).toString())
        }
        val size = sizeText.toIntOrNull()
        // "Buy at" a little lower / "sell at" a little higher than now (half an ATR), or a market order now.
        val atrNow = sig?.atr?.takeIf { !it.isNaN() && it > 0 } ?: 0.0
        val suggested = if (price == null) null else if (side == "LONG") price - 0.5 * atrNow else price + 0.5 * atrNow
        var useLimit by remember(side, product) { mutableStateOf(true) }
        var limitText by remember(side, product) { mutableStateOf(suggested?.let { "%.2f".format(it) } ?: "") }
        val limitVal = limitText.toDoubleOrNull()
        // Your own stop-loss and target (on the share / underlying price). Pre-filled with the app's suggestion;
        // clear the target to use the strategy's own (trailing stop with D / E / F).
        val longSpot = side == "LONG"   // BUY / CE = price going up; SELL / PE = price going down
        val refPrice = suggested ?: price
        var slOn by remember(side, product) { mutableStateOf(true) }
        var slText by remember(side, product) {
            mutableStateOf(refPrice?.takeIf { atrNow > 0 }?.let { "%.2f".format(if (longSpot) it - 1.5 * atrNow else it + 1.5 * atrNow) } ?: "")
        }
        var tpText by remember(side, product) {
            mutableStateOf(refPrice?.takeIf { atrNow > 0 }?.let { "%.2f".format(if (longSpot) it + 3.0 * atrNow else it - 3.0 * atrNow) } ?: "")
        }
        val slVal = slText.toDoubleOrNull()
        val tpVal = tpText.toDoubleOrNull()
        val entryRef = if (useLimit) limitVal else price
        val slError = slOn && (slVal == null || entryRef == null || (longSpot && slVal >= entryRef) || (!longSpot && slVal <= entryRef))
        val tpError = slOn && tpText.isNotBlank() && (tpVal == null || entryRef == null || (longSpot && tpVal <= entryRef) || (!longSpot && tpVal >= entryRef))
        val lot = contract?.lotSize ?: 1
        val unitPrice = when {
            contract == null || price == null -> null
            contract.product == "OPT" -> Pricing.optionPrice(contract, price, now)
            else -> price
        }
        AlertDialog(
            onDismissRequest = { orderSide = null },
            title = {
                Text(
                    when {
                        closing -> "Exit ${position!!.label}"
                        contract != null -> "${if (contract.product == "OPT" || side == "LONG") "Buy" else "Sell"} ${contractLabel(symbol, contract)}"
                        else -> symbol
                    },
                )
            },
            text = {
                Column {
                    when {
                        closing -> Text("Closes your position of ${position!!.qty} at the latest price.")
                        contract == null -> Text(why ?: "Can't place this order.", color = Down)
                        else -> {
                            OutlinedTextField(
                                value = sizeText, onValueChange = { sizeText = it.filter(Char::isDigit) },
                                label = { Text(if (contract.product == "EQ") "Quantity" else "Lots (1 lot = $lot)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                isError = size == null || size < 1,
                            )
                            Spacer(Modifier.height(8.dp))
                            Segmented(listOf("LIMIT" to (if (side == "LONG") "Buy at price" else "Sell at price"), "MARKET" to "Market now"),
                                if (useLimit) "LIMIT" else "MARKET") { useLimit = it == "LIMIT" }
                            if (useLimit) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = limitText, onValueChange = { v -> limitText = v.filter { it.isDigit() || it == '.' } },
                                    label = { Text(if (contract.product == "EQ") "Limit price" else "Limit (on ${if (isIndex) "index" else if (commodity != null) "MCX" else "stock"} price)") },
                                    singleLine = true, isError = limitVal == null || limitVal <= 0,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                )
                                Muted(
                                    if (side == "LONG") "Fills only if the price drops to this level today (suggested: ½ ATR below now). Cancelled at square-off if not filled."
                                    else "Fills only if the price rises to this level today (suggested: ½ ATR above now). Cancelled at square-off if not filled.", 11,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Set my own stop-loss / target", fontSize = 14.sp, modifier = Modifier.weight(1f))
                                androidx.compose.material3.Switch(checked = slOn, onCheckedChange = { slOn = it })
                            }
                            if (slOn) {
                                val on = if (contract.product == "EQ") "" else " (on ${if (isIndex) "index" else if (commodity != null) "MCX" else "stock"} price)"
                                OutlinedTextField(
                                    value = slText, onValueChange = { v -> slText = v.filter { it.isDigit() || it == '.' } },
                                    label = { Text("Stop-loss$on") }, singleLine = true, isError = slError,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                )
                                OutlinedTextField(
                                    value = tpText, onValueChange = { v -> tpText = v.filter { it.isDigit() || it == '.' } },
                                    label = { Text("Target$on (optional)") }, singleLine = true, isError = tpError,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                )
                                val risk = if (slVal != null && entryRef != null) kotlin.math.abs(entryRef - slVal) else null
                                val reward = if (tpVal != null && entryRef != null) kotlin.math.abs(tpVal - entryRef) else null
                                Muted(
                                    when {
                                        slError -> "Stop-loss must be ${if (longSpot) "below" else "above"} the ${if (useLimit) "limit" else "current"} price."
                                        tpError -> "Target must be ${if (longSpot) "above" else "below"} the ${if (useLimit) "limit" else "current"} price."
                                        else -> "Risk ${money(risk)} per ${if (contract.product == "EQ") "share" else "unit"}" +
                                            (if (reward != null && risk != null && risk > 0) " · reward ${money(reward)} · ${"%.1f".format(reward / risk)} : 1" else "") +
                                            (if (tpText.isBlank()) " · no target: the strategy's exit is used" else "")
                                    }, 11,
                                )
                            } else {
                                Muted("Automatic: stop-loss 1.5× ATR, target 2× risk (or the strategy's trailing stop).", 11)
                            }
                            Spacer(Modifier.height(8.dp))
                            val qty = (size ?: 0) * (if (contract.product == "EQ") 1 else lot)
                            val value = (unitPrice ?: 0.0) * qty
                            when (contract.product) {
                                "OPT" -> {
                                    Muted("Premium ≈ ${money(unitPrice)} (estimated) × $qty = ₹${money(value)}", 12)
                                    Muted("Max loss = premium paid. Expiry ${shortDay(contract.expiry)}.", 12)
                                }
                                "FUT" -> {
                                    Muted("Price ≈ ${money(price)} · Qty $qty · Value ₹${money(value)}", 12)
                                    Muted("Margin blocked ≈ ₹${money(value * cfg.futMarginPct / 100)} · Expiry ${shortDay(contract.expiry)}", 12)
                                }
                                else -> Muted("Price ≈ ${money(price)} · Value ≈ ₹${money(value)}", 12)
                            }
                            Muted("Market order · Intraday (MIS) · stop-loss and target set on the ${if (isIndex) "index" else "stock"} price", 12)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Muted("Paper trade with virtual money", 12)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (closing) { onExit(); orderSide = null }
                    else if (contract != null && size != null && size >= 1 && (!useLimit || (limitVal != null && limitVal > 0)) &&
                        !slError && !tpError) {
                        onOrder(side, size, product, if (useLimit) limitVal else null,
                            if (slOn) slVal else null, if (slOn && tpText.isNotBlank()) tpVal else null); orderSide = null
                    }
                    else if (contract == null) orderSide = null
                }) {
                    Text(
                        if (closing) "EXIT" else if (contract == null) "OK" else if (side == "LONG" || contract.product == "OPT") "BUY" else "SELL",
                        color = if (side == "LONG") Accent else Down,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { orderSide = null }) { Text("Cancel") } },
        )
    }
}

/** "Buy at → Sell at" plan with stop-loss, reward:risk and profit per share / lot. */
@Composable
private fun TradePlan(sig: SignalRow, lotUnits: Int?, rupees: Boolean) {
    val short = sig.isShortPlan
    val cur = if (rupees) "₹ " else ""
    val gainPct = if (sig.entry > 0) kotlin.math.abs(sig.target / sig.entry - 1) * 100 else 0.0
    val lossPct = if (sig.entry > 0) kotlin.math.abs(sig.stop / sig.entry - 1) * 100 else 0.0
    val perUnit = kotlin.math.abs(sig.target - sig.entry)
    Section("Trade plan") { Chip(if (short) "SELL HIGH → BUY BACK LOW" else "BUY LOW → SELL HIGH", if (short) Down else Up) }
    Detail(if (short) "Sell at (entry)" else "Buy at (entry)", "$cur${money(sig.entry)}  (${if (short) "+" else "−"}${"%.2f".format(kotlin.math.abs(sig.entry / sig.close - 1) * 100)}% vs now)")
    Detail(if (short) "Buy back at (target)" else "Sell at (target)", "$cur${money(sig.target)}  (+${"%.2f".format(gainPct)}% profit)")
    Detail("Stop-loss", "$cur${money(sig.stop)}  (−${"%.2f".format(lossPct)}%)")
    Detail("Reward : risk", "2 : 1")
    Detail(if (lotUnits != null && lotUnits > 1) "Profit at target, 1 lot ($lotUnits)" else "Profit at target, per share",
        "₹ ${money(perUnit * (lotUnits ?: 1))}")
    Muted(
        when {
            sig.action == "WAIT" -> "No signal right now: this is the plan if a BUY comes. Wait for BUY NOW before entering."
            short -> "Signal is SELL: avoid buying. With futures or a PE you can trade the fall; this plan shows the levels."
            else -> "Place a 'Buy at' order at the entry. If it fills, the stop-loss and target are set for you."
        }, 11,
    )
}

@Composable
private fun Section(title: String, right: @Composable () -> Unit) {
    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        right()
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Muted(label, 13)
        Spacer(Modifier.weight(1f))
        Text(value, fontSize = 14.sp)
    }
}

@Composable
private fun ContractInfo(
    product: String, spot: Double, u: FnoUnderlying, cfg: EngineConfig,
    contractFor: (String, String, Double) -> Pair<Contract?, String?>, now: Long,
) {
    when (product) {
        "FUT" -> {
            val c = contractFor("LONG", "FUT", spot).first
            if (c == null) Muted("No upcoming futures expiry in the F&O file. Tap Update on the F&O tab.", 12)
            else {
                Detail("Contract", contractLabel(u.symbol, c))
                Detail("Lot size", "${u.lotSize}")
                Detail("1 lot value", "₹${money(spot * u.lotSize)}")
                Detail("Margin for 1 lot (≈${cfg.futMarginPct.toInt()}%)", "₹${money(spot * u.lotSize * cfg.futMarginPct / 100)}")
            }
        }
        "OPT" -> {
            val ce = contractFor("LONG", "OPT", spot).first
            val pe = contractFor("SHORT", "OPT", spot).first
            if (ce == null || pe == null) Muted("No upcoming options expiry in the F&O file. Tap Update on the F&O tab.", 12)
            else {
                val ceP = Pricing.optionPrice(ce, spot, now); val peP = Pricing.optionPrice(pe, spot, now)
                Detail("BUY CE (bullish)", "${contractLabel(u.symbol, ce).substringAfter(' ')} ≈ ${money(ceP)}")
                Detail("BUY PE (bearish)", "${contractLabel(u.symbol, pe).substringAfter(' ')} ≈ ${money(peP)}")
                Detail("Lot size", "${u.lotSize}")
                Detail("1 lot cost (CE / PE)", "₹${money(ceP * u.lotSize)} / ₹${money(peP * u.lotSize)}")
                Detail("Volatility used", "%.0f%%".format(ce.sigma * 100))
            }
        }
        else -> Muted("Trading the shares. Switch to Futures or Options to trade F&O.", 12)
    }
}

@Composable
private fun OptionChain(symbol: String, u: FnoUnderlying, spot: Double, candles: List<Candle>?, now: Long) {
    val sigma = candles?.let { Pricing.historicalVolFor(symbol, it) } ?: 0.25
    val expiry = Pricing.nextExpiry(u.optExpiries, LocalDate.now(IST)) ?: u.optExpiries.firstOrNull() ?: return
    val nseExpiry = u.optExpiries.firstOrNull() ?: expiry
    val atm = Pricing.atmStrike(u, symbol, spot)
    val strikes = u.chain.sortedBy { abs(it.strike - atm) }.take(11).sortedBy { it.strike }
    Section("Option chain · ${shortDay(expiry)}") { Muted("vol %.0f%%".format(sigma * 100), 11) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        listOf("CE OI", "CE prev", "CE est", "Strike", "PE est", "PE prev", "PE OI").forEachIndexed { i, h ->
            Text(h, fontSize = 10.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(if (i == 3) 1.2f else 1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    HorizontalDivider()
    strikes.forEach { r ->
        val ce = Pricing.optionPrice(Contract("OPT", u.lotSize, "CE", r.strike, expiry, sigma), spot, now)
        val pe = Pricing.optionPrice(Contract("OPT", u.lotSize, "PE", r.strike, expiry, sigma), spot, now)
        val isAtm = r.strike == atm
        Row(
            Modifier.fillMaxWidth().background(if (isAtm) Accent.copy(alpha = 0.08f) else Color.Transparent).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cells = listOf(compactOi(r.ceOi), money(r.ceSettle), money(ce), money(r.strike), money(pe), money(r.peSettle), compactOi(r.peOi))
            cells.forEachIndexed { i, t ->
                Text(
                    t, fontSize = 11.sp, modifier = Modifier.weight(if (i == 3) 1.2f else 1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontWeight = if (i == 3) FontWeight.Medium else FontWeight.Normal,
                    color = when { i < 3 && r.strike < spot -> Up; i > 3 && r.strike > spot -> Up; else -> Color.Unspecified },
                )
            }
        }
        HorizontalDivider()
    }
    Muted("prev / OI = NSE settlement and open interest for ${shortDay(nseExpiry)} expiry, previous trading day. " +
        "est = estimated premium now. Green = in the money.", 10)
}

private fun compactOi(x: Long): String = when {
    x >= 10_000_000 -> "%.1fCr".format(x / 10_000_000.0)
    x >= 100_000 -> "%.1fL".format(x / 100_000.0)
    x >= 1_000 -> "%.1fK".format(x / 1_000.0)
    else -> x.toString()
}

@Composable
fun ActionChip(action: String) = when (action) {
    "BUY NOW" -> Chip("BUY NOW", Up)
    "HOLD" -> Chip("HOLD", Accent)
    "SELL NOW" -> Chip("SELL NOW", Down)
    "STAY OUT" -> Chip("STAY OUT", Down)
    else -> Chip(action, Color.Gray)
}

/** Candles + 20 EMA, with ▲ BUY / ▼ SELL markers and a HOLD (green) / STAY OUT (red) band along the bottom. */
@Composable
fun CandleChart(c: List<Candle>, ema: List<Double>, events: List<Int>? = null, regime: List<Int>? = null) {
    Canvas(Modifier.fillMaxWidth().height(240.dp)) {
        val band = 8f
        val pad = 14f                                   // room for markers above/below candles
        val plotH = size.height - band - 2 * pad - 4f
        val emaValid = ema.filter { !it.isNaN() }
        val hi = max(c.maxOf { it.high }, emaValid.maxOrNull() ?: Double.MIN_VALUE)
        val lo = min(c.minOf { it.low }, emaValid.minOrNull() ?: Double.MAX_VALUE)
        val range = if (hi - lo > 0) hi - lo else 1.0
        val w = size.width / c.size
        fun y(p: Double) = (pad + (hi - p) / range * plotH).toFloat()
        regime?.forEachIndexed { i, r ->
            if (r != 0) {
                val col = if (r == 1) Up else Down
                drawRect(col.copy(alpha = 0.06f), Offset(i * w, 0f), Size(w, size.height - band))
                drawRect(col.copy(alpha = 0.7f), Offset(i * w, size.height - band), Size(w, band))
            }
        }
        c.forEachIndexed { i, k ->
            val x = i * w + w / 2
            val col = if (k.close >= k.open) Up else Down
            drawLine(col, Offset(x, y(k.high)), Offset(x, y(k.low)), strokeWidth = 1.5f)
            val top = y(max(k.open, k.close))
            val bottom = y(min(k.open, k.close))
            drawRect(col, Offset(x - w * 0.35f, top), Size(w * 0.7f, max(bottom - top, 1.5f)))
        }
        val path = Path()
        var started = false
        ema.forEachIndexed { i, v ->
            if (!v.isNaN()) {
                val x = i * w + w / 2
                if (!started) { path.moveTo(x, y(v)); started = true } else path.lineTo(x, y(v))
            }
        }
        drawPath(path, Accent, style = Stroke(width = 2f))
        events?.forEachIndexed { i, e ->
            if (e == 0 || i >= c.size) return@forEachIndexed
            val x = i * w + w / 2
            val s = max(5f, min(9f, w * 0.6f))
            val tri = Path()
            if (e == 1) {
                val top = y(c[i].low) + 3f
                tri.moveTo(x, top); tri.lineTo(x - s, top + s * 1.4f); tri.lineTo(x + s, top + s * 1.4f)
            } else {
                val bottom = y(c[i].high) - 3f
                tri.moveTo(x, bottom); tri.lineTo(x - s, bottom - s * 1.4f); tri.lineTo(x + s, bottom - s * 1.4f)
            }
            tri.close()
            drawPath(tri, if (e == 1) Up else Down)
        }
    }
}
