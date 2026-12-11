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
import com.bws.trader.data.Market
import com.bws.trader.data.Notifier
import com.bws.trader.data.NseFno
import com.bws.trader.data.Runner
import com.bws.trader.data.Store
import com.bws.trader.data.TradeWorker
import kotlinx.coroutines.Dispatchers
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
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { AppTheme { TraderApp() } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Accent)
    else lightColorScheme(primary = Accent, background = Color.White, surface = Color.White)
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
    var openStock by rememberSaveable { mutableStateOf<String?>(null) }

    val say: (String) -> Unit = { m -> scope.launch { snack.showSnackbar(m) } }
    val refresh: () -> Unit = {
        if (!busy) {
            busy = true
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { Runner.runCycle(ctx) } }
                busy = false
                tick++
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
            delay(60_000)
            if (Market.isOpen(Instant.now().epochSecond)) refresh() else tick++
        }
    }

    val signals = remember(tick) { Store.signals(ctx) }
    val ltp = remember(tick) { Store.ltp(ctx) }
    val state = remember(tick) { synchronized(Store.lock) { Store.state(ctx) } }
    val cfg = remember(tick) { Store.config(ctx) }
    val watch = remember(tick) { Store.watchlist(ctx) }
    val status = remember(tick) { Store.status(ctx) }
    val fno = remember(tick) { Store.fno(ctx) }
    val equities = remember(tick) { Store.equities(ctx) }

    val stock = openStock
    if (stock != null) {
        BackHandler { openStock = null }
        StockScreen(
            symbol = stock, row = signals.find { it.symbol == stock }, ltp = ltp[stock],
            position = state.positions[stock], fno = fno?.items?.get(stock), cfg = cfg, snack = snack,
            suggestedSize = { side, product -> Actions.suggestedSize(ctx, stock, side, product) },
            contractFor = { side, product, spot -> Actions.contractFor(ctx, stock, side, product, spot) },
            onBack = { openStock = null },
            onOrder = { side, size, product -> say(Actions.order(ctx, stock, side, size, product)); tick++ },
            onExit = { say(Actions.exit(ctx, stock)); tick++ },
            inWatch = stock in watch,
            onToggleWatch = {
                if (stock in watch) { Store.setWatchlist(ctx, watch - stock); say("$stock removed from watchlist") }
                else if (watch.size >= WATCHLIST_MAX) say("Watchlist is full ($WATCHLIST_MAX)")
                else { Store.setWatchlist(ctx, watch + stock); refresh(); say("$stock added to watchlist") }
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
                    0 -> WatchlistScreen(watch, signals, ltp, state.positions.keys, fno, equities,
                        onOpen = { openStock = it },
                        onAdd = { s -> Store.setWatchlist(ctx, watch + s); tick++; refresh(); say("$s added to watchlist") })
                    1 -> FnoScreen(fno, watch, fnoBusy,
                        onUpdate = { updateFno(true) },
                        onOpen = { openStock = it },
                        onToggleWatch = { s ->
                            if (s in watch) Store.setWatchlist(ctx, watch - s)
                            else if (watch.size >= WATCHLIST_MAX) say("Watchlist is full ($WATCHLIST_MAX)")
                            else { Store.setWatchlist(ctx, watch + s); refresh() }
                            tick++
                        })
                    2 -> OrdersScreen(state.orders)
                    3 -> PositionsScreen(state, cfg, ltp, onExit = { s -> say(Actions.exit(ctx, s)); tick++ })
                    else -> AccountScreen(ctx, state, cfg, ltp,
                        onReset = { Store.resetAccount(ctx); tick++; say("Paper account reset") },
                        onSaved = { tick++; say("Settings saved") })
                }
            }
        }
    }
}
