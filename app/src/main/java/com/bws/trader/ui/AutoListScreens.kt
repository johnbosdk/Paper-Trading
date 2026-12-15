@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.bws.trader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bws.trader.core.Commodities
import com.bws.trader.core.ScanHit
import com.bws.trader.core.SignalRow
import com.bws.trader.data.Store

/** Kite-style numbered list tabs: 1, 4, 5 are yours; 2 and 3 fill themselves. */
val LIST_NAMES = linkedMapOf(
    1 to "My list",
    2 to "Buy now",
    3 to "Options",
    4 to "List 4",
    5 to "List 5",
    6 to "MCX",
    7 to "Top movers",
)

/** Underlined tabs for the 7 lists (design A). Swipe the list below to move between them. */
@Composable
fun ListSelector(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 6.dp),
    ) {
        LIST_NAMES.forEach { (idx, name) ->
            val on = idx == selected
            Column(
                Modifier.clickable { onSelect(idx) }.padding(horizontal = 8.dp).width(androidx.compose.foundation.layout.IntrinsicSize.Max),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(name, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp))
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) Accent else Color.Transparent, RoundedCornerShape(1.dp)))
            }
        }
    }
    HorizontalDivider(color = Hairline)
}

/** Automatic BUY lists. options = list 3 (F&O names with a suggested CE to buy). */
@Composable
fun AutoListScreen(
    result: Store.ScanResult?, options: Boolean, scanning: Boolean, scanOn: Boolean,
    ltp: Map<String, Double>, onOpen: (String) -> Unit, onScanNow: () -> Unit,
) {
    val hits = if (options) result?.options.orEmpty() else result?.stocks.orEmpty()
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (options) "F&O stocks with a fresh BUY signal" else "Stocks with a fresh BUY signal",
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                )
                Muted(
                    when {
                        scanning -> "Scanning now…"
                        result == null -> if (scanOn) "First scan starts after the next refresh" else "Scanner is off (Account > Settings)"
                        else -> "Updated ${hhmm(result.time)} · ${result.scanned} scanned · ${result.universe} · new signals after each 15-min candle"
                    }, 11,
                )
            }
            if (scanning) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else OutlinedButton(onClick = onScanNow) { Text("Scan now") }
        }
        HorizontalDivider()
        if (hits.isEmpty()) {
            EmptyState(
                if (result == null) "No scan yet."
                else "No BUY signals in the latest session right now. This list fills itself as signals fire.",
            )
        } else {
            LazyColumn {
                items(hits, key = { (if (options) "o_" else "s_") + it.symbol }) { h ->
                    val price = ltp[h.symbol] ?: h.close
                    val pct = if (h.prevClose > 0) (price / h.prevClose - 1) * 100 else h.changePct
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(h.symbol) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(h.symbol, fontSize = 15.sp)
                                ActionChip(h.action)
                                if (h.isFno && !options) Chip("F&O", Color(0xFF8E5BD8))
                            }
                            Spacer(Modifier.height(3.dp))
                            Muted("Signal ${hhmm(h.signalTime)} · ${h.bull}/6 bull · RSI ${"%.0f".format(h.rsi)}", 11)
                            if (!h.entry.isNaN()) Muted("Buy at ${money(h.entry)} → Sell at ${money(h.target)} · SL ${money(h.stop)}", 11)
                            if (options && h.optLabel.isNotEmpty()) {
                                Muted("Buy ${h.optLabel.substringAfter(' ')} ≈ ${money(h.optPremium)} (est.) · lot ${h.lotSize} · ₹${money(h.optPremium * h.lotSize)}/lot", 11)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(money(price), fontSize = 15.sp, color = pnlColor(pct))
                            Muted("${signed(pct)}%", 11)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** List 6: MCX commodities with estimated rupee prices and live signals. Tap one to trade futures / options (paper). */
@Composable
fun CommodityScreen(signals: List<SignalRow>, ltp: Map<String, Double>, onOpen: (String) -> Unit) {
    val bySym = signals.associateBy { it.symbol }
    Column {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("MCX commodities (estimated ₹ prices)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Muted("From global futures × live USD/INR. Calibrate each once to your broker's MCX price for accuracy. " +
                "Paper trades 9 AM - 11:15 PM; add a commodity to list 1, 4 or 5 for automatic trades.", 11)
        }
        HorizontalDivider()
        LazyColumn {
            items(Commodities.ALL, key = { it.symbol }) { c ->
                val r = bySym[c.symbol]
                val price = ltp[c.symbol] ?: r?.close
                val pct = if (r != null && r.prevClose > 0 && price != null) (price / r.prevClose - 1) * 100 else 0.0
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(c.symbol) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.symbol, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Muted("MCX · lot ${c.lotText}", 10)
                            if (r == null) Chip("NO DATA", Color.Gray)
                            else ActionChip(r.action.ifEmpty { when (r.signal) { 1 -> "BUY NOW"; -1 -> "SELL NOW"; else -> "WAIT" } })
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (price == null) "--" else "₹ " + money(price), fontSize = 15.sp, color = pnlColor(pct))
                        Muted("${c.unit} · ${signed(pct)}%", 11)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** List 7: today's top gainers, top losers, most active stocks and F&O options among them, with BUY / HOLD / SELL. */
@Composable
fun MoversScreen(m: com.bws.trader.core.MoversResult?, ltp: Map<String, Double>, cfg: com.bws.trader.core.EngineConfig,
                 scanning: Boolean, onOpen: (String, Boolean) -> Unit, onScanNow: () -> Unit, onQuick: (String) -> Unit = {}) {
    var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("G") }
    Column {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            // Plain row of 4 equal tabs (a scrolling row here made the tabs invisible and left a big gap).
            Segmented(listOf("G" to "Gainers", "L" to "Losers", "A" to "Active", "O" to "Options"), tab) { tab = it }
            Spacer(Modifier.height(6.dp))
            Muted(
                (if (m == null) "Not scanned yet. " else "Updated ${hhmm(m.time)} from the 15-min scan (Nifty list + all F&O). ") +
                    "Suggestions use your strategy ${cfg.strategy}. " +
                    if (cfg.tradeMovers && cfg.autoTrade) "Auto trading is ON for these." else "Tap \"Top movers\" at the top to auto-trade these.",
                11,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onScanNow, enabled = !scanning) { Text(if (scanning) "Scanning…" else "Scan now") }
                if (scanning) { Spacer(Modifier.size(8.dp)); CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
            }
        }
        HorizontalDivider()
        val list = when (tab) { "L" -> m?.losers; "A" -> m?.active; "O" -> m?.options; else -> m?.gainers }.orEmpty()
        // BUY / HOLD / SELL on the latest 15-min candle, checked against your strategy (same rules as auto trading).
        // Worked out in the background so scrolling stays smooth.
        val advice by androidx.compose.runtime.produceState<Map<String, Pair<String, String?>>>(emptyMap(), list, cfg.strategy) {
          value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val nifty = com.bws.trader.data.Runner.candleCache["NIFTY"]
            list.associate { r ->
                val c = com.bws.trader.data.Runner.candleCache[r.symbol]?.takeIf { it.size > 200 }
                val act = c?.let { com.bws.trader.core.Indicators.marks(com.bws.trader.core.Indicators.analyze(it).state).action } ?: ""
                val side = when (act) { "BUY NOW", "HOLD" -> "LONG"; "SELL NOW", "STAY OUT" -> "SHORT"; else -> null }
                val why = if (c != null && side != null)
                    com.bws.trader.core.Strategy.blockReason(cfg.strategy, c, nifty, side, high52 = com.bws.trader.data.Runner.high52[r.symbol])
                else null
                r.symbol to (act to why)
            }
          }
        }
        if (list.isEmpty()) EmptyState(
            if (tab == "O") "No F&O stocks among today's movers yet." else "No data yet. The list fills after the first 15-minute candle (around 9:30 AM).",
        )
        LazyColumn {
            items(list, key = { it.symbol }) { r ->
                val price = ltp[r.symbol] ?: r.last
                val (act, why) = advice[r.symbol] ?: ("" to null)
                Row(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(r.symbol, tab == "O") }, onLongClick = { onQuick(r.symbol) })
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(if (tab == "O") r.optLabel else r.symbol, fontSize = 15.sp)
                        Spacer(Modifier.height(3.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (act.isNotEmpty()) ActionChip(act) else Chip("NO DATA", Color.Gray)
                        }
                        Muted(
                            when {
                                tab == "O" -> "Premium ≈ ₹${money(r.optPremium)} (est.) · lot ${r.lot} · ${r.symbol} ${signed(r.pct)}%"
                                else -> "Traded today ₹ ${"%.1f".format(r.turnover / 1e7)} Cr"
                            } + if (why != null) " · ${cfg.strategy}: skip ($why)" else "",
                            11,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        FlashPrice(price, pnlColor(r.pct))
                        Muted("${signed(r.pct)}%", 11)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
