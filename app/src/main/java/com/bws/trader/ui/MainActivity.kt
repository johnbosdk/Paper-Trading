package com.bws.trader.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.bws.trader.data.Actions
import com.bws.trader.data.AutoLists
import com.bws.trader.data.Market
import com.bws.trader.data.Notifier
import com.bws.trader.data.NseFno
import com.bws.trader.data.Runner
import com.bws.trader.data.Store
import com.bws.trader.data.TradeWorker
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

class MainActivity : ComponentActivity() {
    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Notifier.ensureChannel(this)
        TradeWorker.schedule(this)
        com.bws.trader.data.LiveService.sync(this)   // updates every 30 / 60 s in the background if chosen
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { AppTheme { TraderApp() } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    // "Midnight" (design A) in dark mode, a matching clean white in light mode; follows the phone's setting.
    val dark = isSystemInDarkTheme()
    Palette.dark = dark
    val scheme = if (dark) darkColorScheme(
        primary = Accent, background = Color(0xFF0E1014), surface = Color(0xFF0E1014),
        surfaceVariant = Color(0xFF171A21), surfaceContainer = Color(0xFF12151A),
        onBackground = Color(0xFFE8EAED), onSurface = Color(0xFFE8EAED), onSurfaceVariant = Color(0xFF9AA0A6),
        outlineVariant = Color(0xFF2A2F38), secondaryContainer = Color(0xFF22324F),
    ) else lightColorScheme(
        primary = Accent, background = Color.White, surface = Color.White,
        surfaceVariant = Color(0xFFF1F3F6), surfaceContainer = Color(0xFFF5F6F8),
        onBackground = Color(0xFF15171C), onSurface = Color(0xFF15171C), onSurfaceVariant = Color(0xFF5B616E),
        outlineVariant = Color(0xFFE3E6EB), secondaryContainer = Color(0xFFE7EEFC),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

private data class TabItem(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

@Composable
fun TraderApp() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var listIdx by rememberSaveable { mutableIntStateOf(1) }
    var calTick by remember { mutableIntStateOf(0) }
    var openStock by rememberSaveable { mutableStateOf<String?>(null) }

    val say: (String) -> Unit = { m -> scope.launch { snack.showSnackbar(m) } }
    var scanBusy by remember { mutableStateOf(false) }
    val scan: (Boolean) -> Unit = { force ->
        if (!scanBusy) {
            scanBusy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) { runCatching { AutoLists.scanIfDue(ctx, force) }.getOrElse { "Scan failed: ${it.message}" } }
                scanBusy = false
                tick++
                if (force && msg != null) say(msg)
            }
        }
    }
    val refresh: () -> Unit = {
        if (!busy) {
            busy = true
            scope.launch {
                withContext(Dispatchers.IO) {
                    if (Store.config(ctx).let { it.tradeMarket || it.tradeMovers }) runCatching { AutoLists.scanIfDue(ctx) }   // fresh candles
                    runCatching { Runner.runCycle(ctx) }
                }
                busy = false
                tick++
                scan(false)
            }
        }
    }
    var fnoBusy by remember { mutableStateOf(false) }
    val updateFno: (Boolean) -> Unit = { announce ->
        if (!fnoBusy) {
            fnoBusy = true
            scope.launch {
                val msg = withContext(Dispatchers.IO) { runCatching { NseFno.download(ctx) }.getOrElse { "F&O update failed: ${it.message}" } }
                fnoBusy = false
                tick++
                if (announce || msg.startsWith("Couldn't")) say(msg)
            }
        }
    }
    LaunchedEffect(Unit) {
        if (withContext(Dispatchers.IO) { NseFno.isStale(ctx) }) updateFno(false)
    }
    LaunchedEffect(Unit) {
        val msg = withContext(Dispatchers.IO) {
            Store.equities(ctx)                       // load the saved list in the background
            if (NseFno.equitiesStale(ctx)) runCatching { NseFno.downloadEquities(ctx) }.getOrNull() else null
        }
        tick++
        if (msg != null && msg.startsWith("Couldn't")) say(msg)
    }
    LaunchedEffect(Unit) {
        refresh()
        while (true) {
            // With live updates on, the background service does the work; the screen re-reads the results
            // at least every 30 seconds, so a 5-minute update setting still shows new prices promptly.
            val sec = Store.liveSec(ctx)
            delay(if (sec > 0) minOf(maxOf(sec, 2), 30) * 1000L else 60_000L)
            if (sec > 0) { tick++; continue }
            val t = Instant.now().epochSecond
            // NSE hours: every minute. MCX evening: every minute too (NSE prices are only re-fetched every 30 min then).
            if (Market.isOpen(t) || Market.isCommodityOpen(t)) refresh() else tick++
        }
    }

    val signals = remember(tick) { Store.signals(ctx) }
    // Fast on-screen prices: every second for every stock in the app (up to what one broker request carries),
    // plus the stock you have open and your positions. Screen only; stops and trades still use the 30 / 60 s updates.
    // Paused when the app isn't visible.
    var fast by remember { mutableStateOf<Map<String, Double>>(emptyMap()) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                val began = System.currentTimeMillis()
                val t = Instant.now().epochSecond
                // Every stock in the app: your lists, the scanner's stocks and today's movers, refreshed together.
                val shown = withContext(Dispatchers.IO) {
                    val scan = Store.scanResult(ctx)
                    val movers = Store.movers(ctx)
                    // Options and commodities are refreshed only while their list is open.
                    val extra = if (openStock == null && tab == 0) when (listIdx) {
                        3 -> scan?.options?.map { it.symbol }.orEmpty()
                        6 -> com.bws.trader.core.Commodities.ALL.map { it.symbol }
                        7 -> movers?.options?.map { it.symbol }.orEmpty()
                        else -> emptyList()
                    } else emptyList()
                    Store.allManual(ctx) + scan?.stocks?.map { it.symbol }.orEmpty() +
                        movers?.let { m -> (m.gainers + m.losers + m.active).map { it.symbol } }.orEmpty() + extra
                }
                // How many one request can carry: Upstox up to 500 keys, Fyers 50 (its limit per request), Yahoo 60 here.
                val cap = when {
                    com.bws.trader.data.Upstox.connected(ctx) -> 500
                    com.bws.trader.data.Fyers.connected(ctx) -> 50
                    else -> 60
                }
                val indices = if (openStock == null && tab == 0) listOf("NIFTY", "BANKNIFTY") else emptyList()
                // Held and open stocks first, then the indices, then the lists.
                val syms = (listOfNotNull(openStock) + Store.stateView(ctx).positions.keys + indices + shown)
                    .distinct().take(cap)
                    .filter { if (com.bws.trader.core.Commodities.isCommodity(it)) Market.isCommodityOpen(t) else Market.isOpen(t) }
                if (syms.isNotEmpty()) {
                    val got = withContext(Dispatchers.IO) {
                        // Many symbols in a few requests; if that fails, one by one for the first few.
                        val batch = runCatching { com.bws.trader.data.Prices.lastPrices(ctx, syms, t) }.getOrDefault(emptyMap())
                        batch.ifEmpty {
                            syms.take(6).map { s -> async { s to runCatching { com.bws.trader.data.Prices.lastPrice(ctx, s, t) }.getOrNull() } }
                                .awaitAll().mapNotNull { (s, p) -> p?.takeIf { !it.isNaN() && it > 0 }?.let { s to it } }.toMap()
                        }
                    }
                    fast = got   // live prices for the stocks above; the rest keep the last full refresh
                }
                // Every second while a broker is connected (one request covers the whole list), or for up to 20 symbols.
                // Otherwise every 2 s for longer lists, so Yahoo doesn't block us. The wait is what's left of the second.
                val live = com.bws.trader.data.Upstox.connected(ctx) || com.bws.trader.data.Fyers.connected(ctx)
                val gap = if (live || syms.size <= 20) 1_000L else 2_000L
                delay((gap - (System.currentTimeMillis() - began)).coerceAtLeast(0L))
            }
        }
    }
    val ltp = remember(tick, fast) { Store.ltp(ctx) + fast }
    val state = remember(tick) { Store.stateView(ctx) }   // cached: re-parsed only when trades change
    val cfg = remember(tick) { Store.config(ctx) }
    val manualIdx = if (listIdx in Store.MANUAL_LISTS) listIdx else 1
    val watch = remember(tick, manualIdx) { Store.manualList(ctx, manualIdx) }
    val allWatch = remember(tick) { Store.allManual(ctx) }
    val scanResult = remember(tick) { Store.scanResult(ctx) }
    val scanOn = remember(tick) { Store.scanOn(ctx) }
    var openProduct by rememberSaveable { mutableStateOf<String?>(null) }
    val status = remember(tick) { Store.status(ctx) }
    val fno = remember(tick) { Store.fno(ctx) }
    val equities = remember(tick) { Store.equities(ctx) }

    // Long-press quick order: which stock, then the side chosen (opens the order box directly).
    var quickSym by remember { mutableStateOf<String?>(null) }
    var openSide by remember { mutableStateOf<String?>(null) }
    val quick: (String) -> Unit = { s -> quickSym = s }
    quickSym?.let { qs ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { quickSym = null },
            title = { Text(qs) },
            text = { Text("Price ${money(ltp[qs] ?: signals.find { it.symbol == qs }?.close)}" +
                (state.positions[qs]?.let { " · you hold ${it.label}" } ?: "")) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { openSide = "LONG"; openProduct = null; openStock = qs; quickSym = null }) {
                    Text("BUY", color = Accent)
                }
            },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    androidx.compose.material3.TextButton(onClick = { openSide = null; openProduct = null; openStock = qs; quickSym = null }) { Text("Chart") }
                    androidx.compose.material3.TextButton(onClick = { openSide = "SHORT"; openProduct = null; openStock = qs; quickSym = null }) {
                        Text("SELL", color = Down)
                    }
                }
            },
        )
    }

    val stock = openStock
    if (stock != null) {
        BackHandler { openStock = null; openProduct = null; openSide = null }
        StockScreen(
            symbol = stock, row = signals.find { it.symbol == stock }, ltp = ltp[stock],
            position = state.positions[stock],
            fno = fno?.items?.get(stock) ?: com.bws.trader.core.Commodities.underlying(
                stock, ltp[stock] ?: signals.find { it.symbol == stock }?.close ?: 0.0, java.time.LocalDate.now(com.bws.trader.core.IST)),
            cfg = cfg, snack = snack, calTick = calTick,
            onCalibrate = { v, est -> val m = com.bws.trader.data.Prices.calibrate(ctx, stock, v, est); if (m.contains("now match")) { say(m); calTick++; refresh() }; m },
            initialProduct = openProduct,
            suggestedSize = { side, product -> Actions.suggestedSize(ctx, stock, side, product) },
            contractFor = { side, product, spot -> Actions.contractFor(ctx, stock, side, product, spot) },
            onBack = { openStock = null; openProduct = null; openSide = null },
            initialOrderSide = openSide,
            onOrder = { side, size, product, limit, sl, tp -> say(Actions.order(ctx, stock, side, size, product, limit, sl, tp)); tick++ },
            onExit = { say(Actions.exit(ctx, stock)); tick++ },
            inWatch = stock in allWatch,
            onToggleWatch = {
                if (stock in allWatch) {
                    Store.MANUAL_LISTS.forEach { i -> Store.setManualList(ctx, i, Store.manualList(ctx, i) - stock) }
                    say("$stock removed from your lists")
                } else if (watch.size >= WATCHLIST_MAX) say("List ${manualIdx} is full ($WATCHLIST_MAX)")
                else { Store.setManualList(ctx, manualIdx, watch + stock); refresh(); say("$stock added to list $manualIdx") }
                tick++
            },
        )
    } else {
        val tabs = listOf(
            TabItem("Watchlist", Icons.Filled.Star), TabItem("F&O", Icons.Filled.DateRange),
            TabItem("Orders", Icons.Filled.List), TabItem("Positions", Icons.Filled.ShoppingCart),
            TabItem("Account", Icons.Filled.Person),
        )
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                NavigationBar {
                    tabs.forEachIndexed { i, t ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = { Icon(t.icon, contentDescription = t.label) },
                            label = { Text(t.label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                Header(tabs[tab].label, status, busy, refresh)
                when (tab) {
                    // Swipe left / right anywhere on the list to move to the next / previous list.
                    0 -> Column(Modifier.pointerInput(listIdx) {
                        var dx = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { dx = 0f },
                            onDragEnd = {
                                val keys = LIST_NAMES.keys.toList()
                                val i = keys.indexOf(listIdx)
                                if (dx < -120 && i < keys.size - 1) listIdx = keys[i + 1]
                                else if (dx > 120 && i > 0) listIdx = keys[i - 1]
                            },
                        ) { _, d -> dx += d }
                    }) {
                        IndexCards(ltp, signals)
                        ListSelector(listIdx) { listIdx = it }
                        when (listIdx) {
                            6 -> CommodityScreen(signals, ltp, onOpen = { s -> openProduct = null; openStock = s })
                            7 -> MoversScreen(remember(tick) { Store.movers(ctx) }, ltp, cfg, scanning = scanBusy || AutoLists.scanning,
                                onOpen = { s, opt -> openProduct = if (opt) "OPT" else null; openStock = s }, onScanNow = { scan(true) },
                                onQuick = quick)
                            2, 3 -> AutoListScreen(scanResult, options = listIdx == 3, scanning = scanBusy || AutoLists.scanning,
                                scanOn = scanOn, ltp = ltp,
                                onOpen = { s -> openProduct = if (listIdx == 3) "OPT" else null; openStock = s },
                                onScanNow = { scan(true) })
                            else -> WatchlistScreen(watch, signals, ltp, state.positions.keys, fno, equities,
                                onOpen = { openStock = it },
                                onAdd = { s -> Store.setManualList(ctx, manualIdx, watch + s); tick++; refresh(); say("$s added to list $manualIdx") },
                                onQuick = quick)
                        }
                    }
                    1 -> FnoScreen(fno, watch, fnoBusy,
                        onUpdate = { updateFno(true) },
                        onOpen = { openStock = it },
                        onToggleWatch = { s ->
                            if (s in watch) Store.setManualList(ctx, manualIdx, watch - s)
                            else if (watch.size >= WATCHLIST_MAX) say("List $manualIdx is full ($WATCHLIST_MAX)")
                            else { Store.setManualList(ctx, manualIdx, watch + s); refresh(); say("$s added to list $manualIdx") }
                            tick++
                        })
                    2 -> OrdersScreen(state.orders, state.pending, onCancel = { id -> say(Actions.cancelOrder(ctx, id)); tick++ })
                    3 -> PositionsScreen(state, cfg, ltp, onExit = { s -> say(Actions.exit(ctx, s)); tick++ },
                        onExitAll = { say(Actions.exitAll(ctx)); tick++ },
                        onSetStops = { s, sl, tp -> say(Actions.setStops(ctx, s, sl, tp)); tick++ })
                    else -> AccountScreen(ctx, state, cfg, ltp,
                        onReset = { Store.resetAccount(ctx); tick++; say("Paper account reset") },
                        onSaved = { tick++; say("Settings saved") })
                }
            }
        }
    }
}
