@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.bws.trader.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.scale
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bws.trader.core.EngineConfig
import com.bws.trader.core.EngineState
import com.bws.trader.core.Equity
import com.bws.trader.core.EquityParser
import com.bws.trader.core.FnoData
import com.bws.trader.core.IST
import com.bws.trader.core.Order
import com.bws.trader.core.PendingOrder
import com.bws.trader.core.PaperEngine
import com.bws.trader.core.SignalRow
import com.bws.trader.core.localDate
import com.bws.trader.data.Market
import com.bws.trader.data.Store
import com.bws.trader.data.Fyers
import com.bws.trader.data.Upstox
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// ───────── Look and formatting ─────────
// "Midnight" look (design A). Follows the phone's dark / light setting: AppTheme sets Palette.dark.
object Palette { @Volatile var dark = true }
val Up: Color get() = if (Palette.dark) Color(0xFF4ADE80) else Color(0xFF15803D)
val Down: Color get() = if (Palette.dark) Color(0xFFF87171) else Color(0xFFDC2626)
val Accent: Color get() = if (Palette.dark) Color(0xFF8AB4FF) else Color(0xFF2457C5)
val CardBg: Color get() = if (Palette.dark) Color(0xFF171A21) else Color(0xFFF1F3F6)
val Hairline: Color get() = if (Palette.dark) Color(0xFF22262E) else Color(0xFFE3E6EB)
val Ink: Color get() = if (Palette.dark) Color(0xFFE8EAED) else Color(0xFF15171C)
// Solid buttons keep the same strong colours in both modes so white text stays readable.
val AccentFill = Color(0xFF2563EB)
val DownFill = Color(0xFFDC2626)
private val inFmt = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN")).apply {
    minimumFractionDigits = 2; maximumFractionDigits = 2
}
private val intFmt = NumberFormat.getIntegerInstance(Locale.forLanguageTag("en-IN"))
private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dateTimeFmt = DateTimeFormatter.ofPattern("dd MMM, HH:mm", Locale.ENGLISH)
private val shortDate = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH)

fun money(x: Double?): String = if (x == null || x.isNaN()) "--" else inFmt.format(x)
fun fmtCount(x: Long): String = intFmt.format(x)
fun signed(x: Double): String = (if (x > 0) "+" else "") + money(x)
fun pnlColor(x: Double): Color = when { x > 0 -> Up; x < 0 -> Down; else -> Color.Gray }
fun hhmm(t: Long): String = Instant.ofEpochSecond(t).atZone(IST).format(timeFmt)
fun dateTime(t: Long): String = Instant.ofEpochSecond(t).atZone(IST).format(dateTimeFmt)
fun shortDay(iso: String): String = runCatching { LocalDate.parse(iso).format(shortDate) }.getOrDefault(iso)

@Composable
fun Muted(text: String, size: Int = 12) =
    Text(text, fontSize = size.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Chip(text: String, color: Color) {
    Text(
        text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun SignalChip(signal: Int?) = when (signal) {
    1 -> Chip("BUY NOW", Up)
    -1 -> Chip("SELL NOW", Down)
    0 -> Chip("WAIT", Color.Gray)
    else -> Chip("NO DATA", Color.Gray)
}

/** A row of choices (like Shares / Futures / Options). */
@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String, enabled: (String) -> Boolean = { true }, onSelect: (String) -> Unit) {
    // Pills: the chosen one filled in the text colour, the others on a soft card colour.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (key, label) ->
            val on = key == selected
            val ok = enabled(key)
            Box(
                Modifier.weight(1f)
                    .background(if (on) Ink else CardBg, RoundedCornerShape(16.dp))
                    .clickable(enabled = ok) { onSelect(key) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 12.sp, maxLines = 1, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = when { !ok -> Color.Gray.copy(alpha = 0.5f); on -> MaterialTheme.colorScheme.background; else -> MaterialTheme.colorScheme.onSurfaceVariant })
            }
        }
    }
}

/** NIFTY 50 and BANK NIFTY cards at the top of the watchlist (design A). */
@Composable
fun IndexCards(ltp: Map<String, Double>, signals: List<SignalRow>) {
    val bySym = signals.associateBy { it.symbol }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("NIFTY" to "NIFTY 50", "BANKNIFTY" to "BANK NIFTY").forEach { (sym, name) ->
            val r = bySym[sym]
            val px = ltp[sym] ?: r?.close
            val chg = if (px != null && r != null && r.prevClose > 0) px - r.prevClose else 0.0
            val pct = if (px != null && r != null && r.prevClose > 0) (px / r.prevClose - 1) * 100 else 0.0
            Column(Modifier.weight(1f).background(CardBg, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 7.dp)) {
                Muted(name, 11)
                Text(money(px), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("${signed(chg)} (${signed(pct)}%)", fontSize = 11.sp, color = pnlColor(chg))
            }
        }
    }
}

@Composable
fun Header(title: String, status: String, busy: Boolean, onRefresh: () -> Unit) {
    val open = Market.isOpen(Instant.now().epochSecond)
    // Compact: one line for title, market status and refresh; one line for auto trading.
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Chip(if (open) "OPEN" else "CLOSED", if (open) Up else Color.Gray)
            Spacer(Modifier.width(4.dp))
            Chip("PAPER", Accent)
            Spacer(Modifier.width(6.dp))
            Text(status, fontSize = 10.sp, color = Color.Gray, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (busy) CircularProgressIndicator(Modifier.size(22.dp).padding(2.dp), strokeWidth = 2.dp)
            else IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
        }
        AutoTradeBar()
        HorizontalDivider()
    }
}

/** On/off switch for automatic paper trading, on every tab: master switch plus Stocks / F&O / MCX. */
@Composable
fun AutoTradeBar() {
    val ctx = LocalContext.current
    var cfg by remember { mutableStateOf(Store.config(ctx)) }
    fun save(f: (com.bws.trader.core.EngineConfig) -> com.bws.trader.core.EngineConfig) {
        val n = f(Store.config(ctx))           // start from the saved settings, change only the switch
        Store.saveConfig(ctx, n)
        cfg = n
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (cfg.autoTrade) "Auto ON" else "Auto OFF", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (cfg.autoTrade) Up else Color.Gray)
        Switch(checked = cfg.autoTrade, onCheckedChange = { on -> save { it.copy(autoTrade = on) } },
            modifier = Modifier.scale(0.75f))
        listOf(
            Triple("Stocks", cfg.autoStocks) { on: Boolean -> save { it.copy(autoStocks = on) } },
            Triple("F&O", cfg.autoFno) { on: Boolean -> save { it.copy(autoFno = on) } },
            Triple("MCX", cfg.autoMcx) { on: Boolean -> save { it.copy(autoMcx = on) } },
            Triple("Whole market", cfg.tradeMarket) { on: Boolean -> save { it.copy(tradeMarket = on) } },
            Triple("Top movers", cfg.tradeMovers) { on: Boolean -> save { it.copy(tradeMovers = on) } },
        ).forEach { (label, on, set) ->
            val active = cfg.autoTrade && on
            Text(
                label,
                color = if (active) Up else Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(end = 6.dp)
                    .border(1.dp, if (active) Up.copy(alpha = 0.45f) else Hairline, RoundedCornerShape(12.dp))
                    .clickable { set(!on) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
    if (!cfg.autoTrade) Muted("Auto trading OFF: no new automatic trades (open trades still keep their stops).", 10)
}

/** A price that briefly flashes green when it ticks up and red when it ticks down, like broker apps. */
@Composable
fun FlashPrice(price: Double?, color: Color, fontSize: Int = 15) {
    var last by remember { mutableStateOf(price) }
    var flash by remember { mutableStateOf(Color.Transparent) }
    androidx.compose.runtime.LaunchedEffect(price) {
        val before = last
        last = price
        if (before != null && price != null && price != before) {
            flash = (if (price > before) Up else Down).copy(alpha = 0.28f)
            kotlinx.coroutines.delay(450)
            flash = Color.Transparent
        }
    }
    val bg by androidx.compose.animation.animateColorAsState(flash, androidx.compose.animation.core.tween(350), label = "flash")
    Text(
        money(price), fontSize = fontSize.sp, color = color, fontWeight = FontWeight.Medium,
        modifier = Modifier.background(bg, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
fun EmptyState(text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { Muted(text, 14) }
}

// ───────── Watchlist ─────────
const val WATCHLIST_MAX = 100

@Composable
fun WatchlistScreen(
    watch: List<String>, signals: List<SignalRow>, ltp: Map<String, Double>, holding: Set<String>, fno: FnoData?,
    equities: List<Equity>, onOpen: (String) -> Unit, onAdd: (String) -> Unit,
    onQuick: (String) -> Unit = {},   // long-press: quick Buy / Sell
) {
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val bySym = signals.associateBy { it.symbol }
    val results = remember(query, equities, fno) {
        if (query.trim().length < 2) emptyList()
        else {
            val indices = fno?.items?.values?.filter { it.isIndex }?.map { Equity(it.symbol, "${it.symbol} index (F&O)", "INDEX") }.orEmpty()
            EquityParser.search(indices + equities, query, 30)
        }
    }
    fun tryAdd(sym: String) {
        val s = sym.trim().uppercase()
        when {
            !Regex("^[A-Z0-9&-]{1,20}$").matches(s) -> error = "Enter a valid NSE symbol"
            s in watch -> error = "$s is already in your watchlist"
            watch.size >= WATCHLIST_MAX -> error = "Watchlist is full ($WATCHLIST_MAX)"
            else -> { onAdd(s); error = null }
        }
    }
    Column {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query, onValueChange = { query = it.uppercase(); error = null },
                label = { Text(if (equities.isEmpty()) "Add NSE symbol, e.g. WIPRO" else "Search ${equities.size} NSE stocks") },
                singleLine = true,
                isError = error != null, supportingText = { error?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.weight(1f),
            )
            if (query.isNotBlank()) TextButton(onClick = { query = ""; error = null }) { Text("Clear") }
        }
        if (query.trim().length >= 2) {
            if (equities.isEmpty()) Muted("  The full NSE stock list is still downloading. You can add a symbol you know exactly:", 11)
            LazyColumn {
                if (results.none { it.symbol == query.trim() }) item {
                    Row(
                        Modifier.fillMaxWidth().clickable { tryAdd(query) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Add \"${query.trim()}\" as typed", color = Accent, modifier = Modifier.weight(1f))
                        Icon(Icons.Filled.Add, contentDescription = null, tint = Accent)
                    }
                    HorizontalDivider()
                }
                items(results, key = { "r_" + it.symbol }) { e ->
                    val inWatch = e.symbol in watch
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(e.symbol) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(e.symbol, fontSize = 15.sp)
                                if (e.series.isNotEmpty() && e.series != "EQ") Chip(e.series, Color.Gray)
                                if (fno?.items?.containsKey(e.symbol) == true) Chip("F&O", Color(0xFF8E5BD8))
                            }
                            Muted(e.name, 11)
                        }
                        IconButton(onClick = { if (!inWatch) tryAdd(e.symbol) }) {
                            Icon(if (inWatch) Icons.Filled.Check else Icons.Filled.Add,
                                contentDescription = if (inWatch) "In watchlist" else "Add to watchlist",
                                tint = if (inWatch) Up else Accent)
                        }
                    }
                    HorizontalDivider()
                }
                if (results.isEmpty() && equities.isNotEmpty()) item { EmptyState("No NSE stock matches \"${query.trim()}\"") }
            }
        } else {
            Muted("  ${watch.size} / $WATCHLIST_MAX · long-press to buy / sell · swipe to change list", 11)
            LazyColumn {
                items(watch, key = { it }) { sym ->
                    val r = bySym[sym]
                    val price = ltp[sym] ?: r?.close
                    val chg = if (price != null && r != null && r.prevClose > 0) price - r.prevClose else 0.0
                    val pct = if (r != null && r.prevClose > 0 && price != null) (price / r.prevClose - 1) * 100 else 0.0
                    val u = fno?.items?.get(sym)
                    Row(
                        Modifier.fillMaxWidth()
                            .combinedClickable(onClick = { onOpen(sym) }, onLongClick = { onQuick(sym) })
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(sym, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Muted(if (u?.isIndex == true) "INDEX" else if (com.bws.trader.core.Commodities.isCommodity(sym)) "MCX" else "NSE", 10)
                                if (!r?.action.isNullOrEmpty()) ActionChip(r!!.action) else SignalChip(r?.signal)
                                if (u != null) Chip("F&O", Color(0xFF8E5BD8))
                                if (sym in holding) Chip("HOLDING", Accent)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            FlashPrice(price, pnlColor(chg))
                            Spacer(Modifier.height(2.dp))
                            Muted("${signed(chg)} (${signed(pct)}%)", 11)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ───────── F&O list ─────────
@Composable
fun FnoScreen(
    fno: FnoData?, watch: List<String>, updating: Boolean,
    onUpdate: () -> Unit, onOpen: (String) -> Unit, onToggleWatch: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("ALL") }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (fno == null) Muted("F&O list not downloaded yet", 13)
                else {
                    val s = fno.items.values.count { !it.isIndex }; val i = fno.items.values.count { it.isIndex }
                    Text("$s stocks + $i indices", fontSize = 14.sp)
                    Muted("NSE F&O file of ${shortDay(fno.asOf)}", 11)
                }
            }
            if (updating) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else OutlinedButton(onClick = onUpdate) { Text("Update") }
        }
        if (fno == null) {
            EmptyState("Tap Update to download the latest F&O list from NSE: lot sizes, expiries and option chains.")
        } else {
        OutlinedTextField(
            value = query, onValueChange = { query = it.uppercase() }, singleLine = true,
            label = { Text("Search F&O symbol") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Box(Modifier.padding(16.dp, 8.dp)) {
            Segmented(listOf("ALL" to "All", "STK" to "Stocks", "IDX" to "Indices"), filter) { filter = it }
        }
        val list = fno.items.values
            .filter { query.isBlank() || it.symbol.contains(query.trim()) }
            .filter { filter == "ALL" || (filter == "IDX") == it.isIndex }
            .sortedWith(compareBy({ !it.isIndex }, { it.symbol }))
        Muted("  ${list.size} shown · tap for chart, option chain and orders", 11)
        LazyColumn {
            items(list, key = { it.symbol }) { u ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(u.symbol) }.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(u.symbol, fontSize = 15.sp)
                            if (u.isIndex) Chip("INDEX", Color(0xFF8E5BD8))
                        }
                        Muted(
                            "Lot ${u.lotSize} · Fut ${u.futExpiries.firstOrNull()?.let { shortDay(it) } ?: "--"} · " +
                                "Opt ${u.optExpiries.firstOrNull()?.let { shortDay(it) } ?: "--"}", 11,
                        )
                    }
                    val inWatch = u.symbol in watch
                    IconButton(onClick = { onToggleWatch(u.symbol) }) {
                        Icon(if (inWatch) Icons.Filled.Check else Icons.Filled.Add,
                            contentDescription = if (inWatch) "In watchlist" else "Add to watchlist",
                            tint = if (inWatch) Up else Accent)
                    }
                }
                HorizontalDivider()
            }
        }
        }
    }
}

// ───────── Orders ─────────
@Composable
fun OrdersScreen(orders: List<Order>, pending: List<PendingOrder> = emptyList(), onCancel: (Long) -> Unit = {}) {
    if (orders.isEmpty() && pending.isEmpty()) {
        EmptyState("No orders yet. Paper orders from signals, Buy-at orders and your Buy/Sell taps appear here.")
    } else LazyColumn {
        if (pending.isNotEmpty()) item { Muted("  Open orders (${pending.size}) · waiting for the price", 12) }
        items(pending, key = { "p_" + it.id }) { o ->
            val buy = o.contract.product == "OPT" || o.spotSide == "LONG"
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip(if (buy) "BUY" else "SELL", if (buy) Accent else Down)
                        Chip("OPEN · LIMIT", Color(0xFFBA7517))
                        Muted(if (o.contract.product == "EQ") "Qty ${o.size}" else "${o.size} lot", 12)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(o.label, fontSize = 15.sp)
                    Muted("Fills ${if (o.spotSide == "LONG") "at or below" else "at or above"} ${money(o.limit)} · placed ${hhmm(o.placedTime)}", 11)
                }
                TextButton(onClick = { onCancel(o.id) }) { Text("Cancel", color = Down) }
            }
            HorizontalDivider()
        }
        if (orders.isNotEmpty()) item { Muted("  Executed (${orders.size})", 12) }
        items(orders.reversed()) { o ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip(o.side, if (o.side == "BUY") Accent else Down)
                        Muted("Qty ${o.qty}", 12)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(o.label, fontSize = 15.sp)
                    Muted("${if (com.bws.trader.core.Commodities.isCommodity(o.symbol)) "MCX" else if (o.product == "EQ") "NSE" else "NFO"} · MIS · ${o.tag}", 11)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Muted(dateTime(o.time), 11)
                    Spacer(Modifier.height(4.dp))
                    Text("@ ${money(o.price)}", fontSize = 14.sp)
                    Chip("COMPLETE", Up)
                }
            }
            HorizontalDivider()
        }
    }
}

// ───────── Positions ─────────
@Composable
fun PositionsScreen(state: EngineState, cfg: EngineConfig, ltp: Map<String, Double>, onExit: (String) -> Unit,
                    onExitAll: () -> Unit = {}, onSetStops: (String, Double?, Double?) -> Unit = { _, _, _ -> }) {
    val now = Instant.now().epochSecond
    val engine = remember(cfg) { PaperEngine(cfg) }
    val today = localDate(now)
    val closedToday = state.trades.filter { localDate(it.exitTime) == today }
    val open = state.positions.values.toList()
    val unreal = open.sumOf { engine.unrealized(it, ltp[it.symbol], now) }
    val booked = closedToday.sumOf { it.net }
    var confirm by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var slEdit by remember { mutableStateOf("") }
    var tpEdit by remember { mutableStateOf("") }

    LazyColumn {
        item {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Muted("Total P&L today", 13)
                Text(signed(unreal + booked), fontSize = 28.sp, color = pnlColor(unreal + booked))
                Muted("Open ${signed(unreal)}  ·  Booked ${signed(booked)}", 12)
                val investedAll = open.sumOf { engine.marginUsed(it) }
                if (open.isNotEmpty()) Muted("Invested ₹${money(investedAll)} → Now ₹${money(investedAll + unreal)}", 12)
                if (open.size > 1) TextButton(onClick = { confirm = "*ALL*" }) { Text("Exit all ${open.size} positions", color = Down) }
            }
            HorizontalDivider()
        }
        if (open.isEmpty() && closedToday.isEmpty()) item { EmptyState("No positions today.") }
        if (open.isNotEmpty()) item { Muted("  Open positions (${open.size})", 12) }
        items(open, key = { "o_" + it.symbol }) { p ->
            val spot = ltp[p.symbol]
            val pnl = engine.unrealized(p, spot, now)
            val mark = spot?.let { engine.markPrice(p, it, now) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Chip(if (p.side == "LONG") "LONG" else "SHORT", if (p.side == "LONG") Accent else Down)
                        if (p.product != "EQ") Chip(if (p.product == "FUT") "FUT" else "OPT", Color(0xFF8E5BD8))
                        if (p.swing) Chip("SWING", Color(0xFF1D9E75))
                        val q = if (p.side == "LONG") p.qty else -p.qty
                        Muted(if (p.product == "EQ") "Qty $q" else "${p.lots} lot · Qty $q", 12)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(p.label, fontSize = 15.sp)
                    Muted("Avg ${money(p.entry)} · LTP ${money(mark)}${if (p.product == "OPT") " (est.)" else ""}", 11)
                    val invested = engine.marginUsed(p)
                    Text(
                        "${if (p.product == "FUT") "Margin" else "Invested"} ₹${money(invested)} → Now ₹${money(invested + pnl)}",
                        fontSize = 12.sp, color = pnlColor(pnl),
                    )
                    Muted("${if (p.product == "EQ") "" else "Stock "}SL ${money(p.sl)}${if (p.trailing) " (trailing)" else " · TGT ${money(p.tp)}"} · ${p.source}", 11)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(signed(pnl), color = pnlColor(pnl), fontSize = 15.sp)
                    TextButton(onClick = { confirm = p.symbol }) { Text("Exit", color = Down) }
                    TextButton(onClick = {
                        slEdit = "%.2f".format(p.sl)
                        tpEdit = if (p.trailing || p.tp.isNaN()) "" else "%.2f".format(p.tp)
                        editing = p.symbol
                    }) { Text("Stops") }
                }
            }
            HorizontalDivider()
        }
        if (closedToday.isNotEmpty()) item { Muted("  Closed today (${closedToday.size})", 12) }
        items(closedToday.reversed()) { t ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.label, fontSize = 14.sp)
                    Muted("${t.side} ${t.qty} · ${money(t.entry)} → ${money(t.exit)} · ${t.reason}", 11)
                }
                Text(signed(t.net), color = pnlColor(t.net))
            }
            HorizontalDivider()
        }
    }
    confirm?.let { sym ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (sym == "*ALL*") "Exit all ${state.positions.size} positions?" else "Exit ${state.positions[sym]?.label ?: sym}?") },
            text = { Text("Closes ${if (sym == "*ALL*") "every open paper position" else "the paper position"} at the latest price.") },
            confirmButton = { TextButton(onClick = { if (sym == "*ALL*") onExitAll() else onExit(sym); confirm = null }) { Text("Exit", color = Down) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
    editing?.let { sym ->
        val pos = state.positions[sym]
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Stops for ${pos?.label ?: sym}") },
            text = {
                Column {
                    Muted("Levels are on the ${if (pos == null || pos.product == "EQ") "share" else "underlying"} price. Leave a box blank to keep its current level.", 12)
                    OutlinedTextField(
                        value = slEdit, onValueChange = { v -> slEdit = v.filter { it.isDigit() || it == '.' } },
                        label = { Text("Stop-loss") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    OutlinedTextField(
                        value = tpEdit, onValueChange = { v -> tpEdit = v.filter { it.isDigit() || it == '.' } },
                        label = { Text("Target") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSetStops(sym, slEdit.toDoubleOrNull(), tpEdit.toDoubleOrNull())
                    editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

// ───────── Account: funds, performance, settings ─────────
@Composable
fun AccountScreen(ctx: Context, state: EngineState, cfg: EngineConfig, ltp: Map<String, Double>, onReset: () -> Unit, onSaved: () -> Unit) {
    val now = Instant.now().epochSecond
    val engine = remember(cfg) { PaperEngine(cfg) }
    val used = state.positions.values.sumOf { engine.marginUsed(it) }
    val unreal = state.positions.values.sumOf { engine.unrealized(it, ltp[it.symbol], now) }
    val realized = state.realized
    val trades = state.trades
    val wins = trades.filter { it.net > 0 }
    val losses = trades.filter { it.net <= 0 }
    val pf = if (losses.sumOf { it.net } < 0) wins.sumOf { it.net } / -losses.sumOf { it.net } else Double.NaN
    var confirm by remember { mutableStateOf(false) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        Muted("Available margin (virtual)", 13)
        Text("₹ ${money(cfg.capital + realized - used)}", fontSize = 28.sp)
        Spacer(Modifier.height(12.dp))
        FundRow("Opening balance", cfg.capital)
        FundRow("Realised P&L (all time)", realized, colored = true)
        FundRow("Unrealised P&L", unreal, colored = true)
        FundRow("Margin / funds used", used)
        FundRow("Account value", cfg.capital + realized + unreal)
        Spacer(Modifier.height(20.dp))
        Text("Performance", fontWeight = FontWeight.Medium)
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        StatRow("Trades", trades.size.toString())
        StatRow("Win rate", if (trades.isEmpty()) "--" else "%.1f%%".format(wins.size * 100.0 / trades.size))
        StatRow("Average win", if (wins.isEmpty()) "--" else money(wins.sumOf { it.net } / wins.size))
        StatRow("Average loss", if (losses.isEmpty()) "--" else money(losses.sumOf { it.net } / losses.size))
        StatRow("Profit factor", if (pf.isNaN()) "--" else "%.2f".format(pf))
        for (prod in listOf("EQ" to "Shares", "FUT" to "Futures", "OPT" to "Options")) {
            val t = trades.filter { it.product == prod.first }
            if (t.isNotEmpty()) StatRow("${prod.second} P&L (${t.size} trades)", signed(t.sumOf { it.net }))
        }
        StatRow("Charges paid", money(trades.sumOf { it.costs }))
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Reset paper account", color = Down) }
        Spacer(Modifier.height(24.dp))
        SettingsSection(ctx, cfg, onSaved)
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Reset paper account?") },
            text = { Text("Deletes all paper positions, orders and trade history. This can't be undone.") },
            confirmButton = { TextButton(onClick = { onReset(); confirm = false }) { Text("Reset", color = Down) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FundRow(label: String, value: Double, colored: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Muted(label, 14)
        Spacer(Modifier.weight(1f))
        Text(if (colored) signed(value) else money(value), color = if (colored) pnlColor(value) else Color.Unspecified)
    }
    HorizontalDivider()
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Muted(label, 14); Spacer(Modifier.weight(1f)); Text(value)
    }
}

@Composable
private fun SettingsSection(ctx: Context, cfg: EngineConfig, onSaved: () -> Unit) {
    var capital by remember(cfg) { mutableStateOf(cfg.capital.toLong().toString()) }
    var risk by remember(cfg) { mutableStateOf(cfg.riskPct.toString()) }
    var maxPos by remember(cfg) { mutableStateOf(cfg.maxPositions.toString()) }
    var shorts by remember(cfg) { mutableStateOf(cfg.allowShorts) }
    var mode by remember(cfg) { mutableStateOf(cfg.fnoMode) }
    var strategy by remember(cfg) { mutableStateOf(cfg.strategy) }
    var swing by remember(cfg) { mutableStateOf(cfg.swing) }
    var futMargin by remember(cfg) { mutableStateOf(cfg.futMarginPct.toString()) }
    var optBudget by remember(cfg) { mutableStateOf(cfg.optBudgetPct.toString()) }
    var scanOn by remember { mutableStateOf(Store.scanOn(ctx)) }
    var universe by remember { mutableStateOf(Store.scanUniverse(ctx)) }
    var nSig by remember { mutableStateOf(Store.notifySignals(ctx)) }
    var liveSec by remember { mutableStateOf(Store.liveSec(ctx)) }
    var nTrade by remember { mutableStateOf(Store.notifyTrades(ctx)) }
    var upKey by remember { mutableStateOf(Store.upstoxKey(ctx)) }
    var upSecret by remember { mutableStateOf(Store.upstoxSecret(ctx)) }
    var upRedirect by remember { mutableStateOf(Store.upstoxRedirect(ctx)) }
    var upAnalytics by remember { mutableStateOf("") }
    var upCode by remember { mutableStateOf("") }
    var upMsg by remember { mutableStateOf("") }
    var upBusy by remember { mutableStateOf(false) }
    var fyKey by remember { mutableStateOf(Store.fyersAppId(ctx)) }
    var fySecret by remember { mutableStateOf(Store.fyersSecret(ctx)) }
    var fyRedirect by remember { mutableStateOf(Store.fyersRedirect(ctx)) }
    var fyCode by remember { mutableStateOf("") }
    var fyPin by remember { mutableStateOf("") }
    var fyMsg by remember { mutableStateOf("") }
    var fyBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }

    Text("Settings", fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(8.dp))
    Text("Paper account", fontWeight = FontWeight.Medium)
    NumberField("Virtual capital (₹)", capital) { capital = it }
    NumberField("Risk per trade (% of capital)", risk) { risk = it }
    NumberField("Max open positions", maxPos) { maxPos = it }
    Spacer(Modifier.height(8.dp))
    Text("Trading", fontWeight = FontWeight.Medium)
    Muted("Auto trading on/off (Stocks, F&O, MCX) is the switch at the top of every screen.", 12)
    ToggleRow("Allow short trades (shares and futures)", shorts) { shorts = it }
    ToggleRow("Swing mode for shares (hold for days)", swing) { swing = it }
    Muted("On: shares trade on DAILY candles like the 5-year test. Each morning after 9:15 the app checks yesterday's daily " +
        "candle, buys on BUY and sells on SELL at the open, and holds overnight (no 3:15 square-off, ~0.25% delivery charges, " +
        "long only). Stops are still watched live. F&O and MCX stay intraday. Best with strategy E.", 11)
    Spacer(Modifier.height(8.dp))
    Text("Strategy for automatic trades", fontWeight = FontWeight.Medium)
    Muted("Same letters as the 5-year comparison (india_stocks_analyzer.py --compare). Pick the version that tested best. " +
        "Your own Buy/Sell taps are never blocked, but they do get the strategy's target (G, H) or trailing stop (D, E, F). " +
        "The tests used daily candles: on 15-minute candles F, G and H are untested.", 12)
    com.bws.trader.core.Strategy.NAMES.forEach { (key, label) ->
        Row(Modifier.fillMaxWidth().clickable { strategy = key }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.RadioButton(selected = strategy == key, onClick = { strategy = key })
            Column {
                Text(label, fontSize = 14.sp)
                Muted(
                    when (key) {
                        "A" -> "Every BUY / SELL signal. Fixed stop-loss and 2× target."
                        "B" -> "Only when the stock and NIFTY are above their 200-candle average (shorts: below)."
                        "C" -> "B, and the stock beat NIFTY over the last ~5 sessions (shorts: did worse)."
                        "D" -> "Every signal, but no fixed target: the stop trails 2.5× ATR behind the price."
                        "E" -> "C entries with D's trailing stop. 5-year test: 35% wins, best reliable profit."
                        "F" -> "E, but only when all 6 points agree, volume is above average and the price is within 10% of the " +
                            "52-week high. Test: 42% wins but only 50 trades in 5 years (too few to trust)."
                        "G" -> "C entries, target at half the stop distance. Test: ~70% wins but almost no profit after costs."
                        else -> "F's A+ entries with G's quick target. Test: 64% wins and it LOST money."
                    }, 11,
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text("F&O", fontWeight = FontWeight.Medium)
    Muted("How signals on F&O stocks are traded. Indices always use futures or options.", 12)
    Spacer(Modifier.height(6.dp))
    Segmented(listOf("EQ" to "Shares", "FUT" to "Futures", "OPT" to "Options"), mode) { mode = it }
    Muted(
        when (mode) {
            "FUT" -> "BUY signal = buy 1+ lots of the near-month future; SELL = short it."
            "OPT" -> "BUY signal = buy at-the-money CE; SELL signal = buy at-the-money PE. Premiums are estimates."
            else -> "F&O stocks are traded as shares, like other stocks."
        }, 12,
    )
    NumberField("Futures margin (% of contract value)", futMargin) { futMargin = it }
    NumberField("Max option premium per trade (% of capital)", optBudget) { optBudget = it }
    Spacer(Modifier.height(8.dp))
    Text("Automatic lists 2 and 3", fontWeight = FontWeight.Medium)
    ToggleRow("Scan for BUY signals every 15 minutes", scanOn) { scanOn = it }
    Muted("List 2 scans this index; list 3 scans all F&O stocks + NIFTY and BANKNIFTY. With \"Whole market\" on (top of the " +
        "screen), the app auto-trades every stock this scan covers, plus all MCX commodities. Nifty 500 = the widest choice.", 12)
    Spacer(Modifier.height(6.dp))
    Segmented(listOf("NIFTY100" to "Nifty 100", "NIFTY200" to "Nifty 200", "NIFTY500" to "Nifty 500"), universe) { universe = it }
    Muted(
        when (universe) {
            "NIFTY500" -> "About 550 stocks per scan, roughly 10 MB each time. Best on Wi-Fi."
            "NIFTY100" -> "About 220 stocks per scan, roughly 4 MB each time."
            else -> "About 250 stocks per scan, roughly 5 MB each time."
        }, 12,
    )
    Spacer(Modifier.height(8.dp))
    Text("Price updates", fontWeight = FontWeight.Medium)
    Segmented(listOf("1" to "1 sec", "30" to "30 sec", "60" to "1 min", "0" to "15 min"), liveSec.toString()) { liveSec = it.toInt() }
    Muted(
        if (liveSec == 1) "Your open trades and limit orders are checked every second; watchlists, signals and auto trades " +
            "update every 30 seconds. Runs with the app closed too (a small \"BWS Trader live\" notification stays, 9 AM to " +
            "11:45 PM on trading days). Uses the most battery and data."
        else if (liveSec > 0) "Prices, stops, targets and limit orders are checked every ${if (liveSec == 30) "30 seconds" else "minute"}, " +
            "even with the app closed (a small \"BWS Trader live\" notification stays while it runs, 9 AM to 11:45 PM on " +
            "trading days). New signals still come on each finished 15-minute candle. Uses more battery and data."
        else "Updates about every 15 minutes in the background (Android decides the exact time). Lightest on battery.", 12,
    )
    Spacer(Modifier.height(8.dp))
    Text("Upstox live prices", fontWeight = FontWeight.Medium)
    Muted("Live prices for NSE shares and indices from Upstox. Only prices are read; no orders are placed. Enter the " +
        "API key and secret of your Upstox app and the redirect URL you registered with it. Yahoo prices are used whenever " +
        "Upstox can't answer.", 12)
    OutlinedTextField(value = upKey, onValueChange = { upKey = it }, label = { Text("API key") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = upSecret, onValueChange = { upSecret = it }, label = { Text("API secret") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = upRedirect, onValueChange = { upRedirect = it }, label = { Text("Redirect URL") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = upAnalytics, onValueChange = { upAnalytics = it }, label = { Text("Analytics token (optional, one year)") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    Muted("Optional, and it replaces the daily login. Create it on Upstox's Developer Apps page (Analytics tab, Generate Token) " +
        "and paste it here once. It lasts a year and only reads prices; it can't place orders.", 12)
    OutlinedButton(
        onClick = {
            upBusy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { Upstox.saveAnalytics(ctx, upAnalytics) }
                upBusy = false
                upMsg = if (err.isEmpty()) "Analytics token saved. Prices now use it." else err
                if (err.isEmpty()) { upAnalytics = "" }
            }
        },
        enabled = !upBusy && upAnalytics.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Save analytics token") }
    Muted(Upstox.status(ctx), 12)
    OutlinedButton(
        onClick = {
            Store.setUpstoxApp(ctx, upKey, upSecret, upRedirect)
            val loginIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Upstox.loginUrl(ctx)))
            loginIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            upMsg = runCatching {
                ctx.startActivity(loginIntent)
                "Log in in the browser. The page after login may not load: copy the whole address from the bar and paste it below."
            }.getOrDefault("Couldn't open a browser on this phone.")
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("1. Open Upstox login") }
    OutlinedTextField(value = upCode, onValueChange = { upCode = it }, label = { Text("2. Paste the code or the whole address") },
        singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    Button(
        onClick = {
            Store.setUpstoxApp(ctx, upKey, upSecret, upRedirect)
            upBusy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { Upstox.connect(ctx, upCode) }
                upBusy = false
                upMsg = if (err.isEmpty()) "Connected to Upstox." else err
                if (err.isEmpty()) { upCode = "" }
            }
        },
        enabled = !upBusy && upCode.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
    ) { Text(if (upBusy) "Connecting…" else "2. Connect") }
    OutlinedButton(
        onClick = {
            Upstox.disconnect(ctx)
            upMsg = "Disconnected. Prices come from Yahoo."
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Disconnect Upstox") }
    if (upMsg.isNotEmpty()) Muted(upMsg, 12)
    Spacer(Modifier.height(12.dp))
    Text("Fyers live prices (backup)", fontWeight = FontWeight.Medium)
    Muted("Used only when Upstox can't answer. Same rules: your own Fyers app, prices only, no orders. Fyers logins end at " +
        "6:30 AM. Each morning, renew with your PIN, or log in again in the browser.", 12)
    OutlinedTextField(value = fyKey, onValueChange = { fyKey = it }, label = { Text("App ID") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = fySecret, onValueChange = { fySecret = it }, label = { Text("App secret") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = fyRedirect, onValueChange = { fyRedirect = it }, label = { Text("Redirect URL") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    Muted(Fyers.status(ctx), 12)
    OutlinedButton(
        onClick = {
            Store.setFyersApp(ctx, fyKey, fySecret, fyRedirect)
            val loginIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Fyers.loginUrl(ctx)))
            loginIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            fyMsg = runCatching {
                ctx.startActivity(loginIntent)
                "Log in in the browser. The page after login may not load: copy the whole address from the bar and paste it below."
            }.getOrDefault("Couldn't open a browser on this phone.")
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("1. Open Fyers login") }
    OutlinedTextField(value = fyCode, onValueChange = { fyCode = it }, label = { Text("2. Paste the code or the whole address") },
        singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    Button(
        onClick = {
            Store.setFyersApp(ctx, fyKey, fySecret, fyRedirect)
            fyBusy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { Fyers.connect(ctx, fyCode) }
                fyBusy = false
                fyMsg = if (err.isEmpty()) "Connected to Fyers." else err
                if (err.isEmpty()) { fyCode = "" }
            }
        },
        enabled = !fyBusy && fyCode.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
    ) { Text(if (fyBusy) "Connecting…" else "2. Connect") }
    if (Fyers.canRenew(ctx)) {
        OutlinedTextField(value = fyPin, onValueChange = { fyPin = it.filter { c -> c.isDigit() }.take(6) },
            label = { Text("Fyers PIN (renews today's login)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Button(
            onClick = {
                fyBusy = true
                scope.launch {
                    val err = withContext(Dispatchers.IO) { Fyers.renew(ctx, fyPin) }
                    fyBusy = false
                    fyMsg = if (err.isEmpty()) "Renewed the Fyers login for today." else err
                    if (err.isEmpty()) fyPin = ""
                }
            },
            enabled = !fyBusy && fyPin.length >= 4,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
        ) { Text("Renew with PIN") }
    }
    OutlinedButton(
        onClick = {
            Fyers.disconnect(ctx)
            fyMsg = "Disconnected from Fyers."
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Disconnect Fyers") }
    if (fyMsg.isNotEmpty()) Muted(fyMsg, 12)
    Spacer(Modifier.height(8.dp))
    Text("Notifications", fontWeight = FontWeight.Medium)
    ToggleRow("New BUY / SELL signals", nSig) { nSig = it }
    ToggleRow("Paper trades (entries, exits, stops)", nTrade) { nTrade = it }
    error?.let { Text(it, color = Down, fontSize = 13.sp) }
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = {
            val c = capital.toDoubleOrNull(); val r = risk.toDoubleOrNull(); val m = maxPos.toIntOrNull()
            val fm = futMargin.toDoubleOrNull(); val ob = optBudget.toDoubleOrNull()
            error = when {
                c == null || c < 10_000 -> "Capital must be at least ₹10,000"
                r == null || r <= 0 || r > 10 -> "Risk must be between 0.1 and 10%"
                m == null || m < 1 || m > 20 -> "Max positions must be 1 to 20"
                fm == null || fm < 5 || fm > 100 -> "Futures margin must be 5 to 100%"
                ob == null || ob <= 0 || ob > 20 -> "Option budget must be between 0.1 and 20%"
                else -> null
            }
            if (error == null) {
                Store.saveConfig(ctx, Store.config(ctx).copy(capital = c!!, riskPct = r!!, maxPositions = m!!,
                    allowShorts = shorts, fnoMode = mode, futMarginPct = fm!!, optBudgetPct = ob!!, strategy = strategy, swing = swing))
                Store.setNotify(ctx, nSig, nTrade)
                Store.setLiveSec(ctx, liveSec)
                com.bws.trader.data.LiveService.sync(ctx)
                if (universe != Store.scanUniverse(ctx)) Store.setLastScanKey(ctx, "")   // rescan with the new list
                Store.setScan(ctx, scanOn, universe)
                onSaved()
            }
        },
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
    ) { Text("Save settings") }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { Store.setWatchlist(ctx, Store.DEFAULT_WATCHLIST); onSaved() }, modifier = Modifier.fillMaxWidth()) {
        Text("Reset watchlist to default")
    }
    Spacer(Modifier.height(20.dp))
    Text("How it works", fontWeight = FontWeight.Medium)
    Muted(
        "Signals use 15-minute candles: 6 checks (EMA 20/50, EMA 200, RSI, MACD, Supertrend, VWAP); 4 or more = BUY NOW or SELL NOW. " +
            "Stop-loss 1.5×ATR and target 2× risk, measured on the stock or index price. No new trades after 2:45 PM; " +
            "everything squares off at 3:15 PM. New trades stop for the day after a 2% loss.", 12,
    )
    Spacer(Modifier.height(8.dp))
    Muted(
        "F&O: lot sizes, expiries, strikes and previous-day option prices and OI come from NSE's daily F&O file. " +
            "Futures use the stock price. Live option premiums are estimated (Black-Scholes with recent volatility) " +
            "until a broker feed is connected, so real premiums will differ.", 12,
    )
    Spacer(Modifier.height(8.dp))
    Muted(
        "With the app closed, Android checks about every 15 minutes and may delay checks to save battery. " +
            "For on-time checks, set this app's battery usage to Unrestricted in phone settings.", 12,
    )
    Spacer(Modifier.height(8.dp))
    Muted("Prices: Yahoo Finance (may lag slightly). Paper trading only, no real orders. Not investment advice.", 12)
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
