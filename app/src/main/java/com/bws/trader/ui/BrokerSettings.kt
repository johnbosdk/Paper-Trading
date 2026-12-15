package com.bws.trader.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bws.trader.data.Fyers
import com.bws.trader.data.Store
import com.bws.trader.data.Upstox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val UPSTOX = "Upstox"
private const val FYERS = "Fyers"

/**
 * One section for both live-price brokers: pick the broker, enter its app details, save, and log in inside the app.
 * The login page opens in a window inside the app, and the app reads the code from the redirect itself, so nothing is copied.
 * Prices only; no orders. Each person uses their own broker app and login.
 */
@Composable
fun BrokerSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var broker by remember { mutableStateOf(Store.broker(ctx)) }
    var menuOpen by remember { mutableStateOf(false) }
    val isFyers = broker == FYERS
    var appKey by remember(broker) { mutableStateOf(if (isFyers) Store.fyersAppId(ctx) else Store.upstoxKey(ctx)) }
    var appSecret by remember(broker) { mutableStateOf(if (isFyers) Store.fyersSecret(ctx) else Store.upstoxSecret(ctx)) }
    var appRedirect by remember(broker) { mutableStateOf(if (isFyers) Store.fyersRedirect(ctx) else Store.upstoxRedirect(ctx)) }
    var upAnalytics by remember { mutableStateOf("") }
    var fyPin by remember { mutableStateOf("") }
    var loginUrl by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    fun save() {
        if (isFyers) Store.setFyersApp(ctx, appKey, appSecret, appRedirect)
        else Store.setUpstoxApp(ctx, appKey, appSecret, appRedirect)
    }

    Text("Live prices (brokers)", fontWeight = FontWeight.Medium)
    Muted("Pick a broker, enter its app details, and save. Only prices are read; no orders are placed. Yahoo prices are " +
        "used whenever the broker can't answer.", 12)
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = broker,
            onValueChange = {},
            readOnly = true,
            label = { Text("Broker") },
            trailingIcon = { Text(if (menuOpen) "▴" else "▾", fontSize = 16.sp, color = AccentFill) },
            modifier = Modifier.fillMaxWidth(),
        )
        // A clear layer over the field, so a tap anywhere on it opens the menu
        Box(Modifier.matchParentSize().clickable { menuOpen = true })
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            BrokerMenuItem(UPSTOX, "Main live prices · API key", selected = !isFyers) {
                broker = UPSTOX; Store.setBroker(ctx, UPSTOX); menuOpen = false; msg = ""
            }
            BrokerMenuItem(FYERS, "Backup live prices · App ID", selected = isFyers) {
                broker = FYERS; Store.setBroker(ctx, FYERS); menuOpen = false; msg = ""
            }
        }
    }
    OutlinedTextField(value = appKey, onValueChange = { appKey = it },
        label = { Text(if (isFyers) "App ID" else "API key") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = appSecret, onValueChange = { appSecret = it },
        label = { Text(if (isFyers) "App secret" else "API secret") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedTextField(value = appRedirect, onValueChange = { appRedirect = it },
        label = { Text("Redirect URL") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    OutlinedButton(
        onClick = { save(); msg = "Saved the $broker details." },
        enabled = !busy && appKey.isNotBlank() && appSecret.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Save") }

    if (!isFyers) {
        OutlinedTextField(value = upAnalytics, onValueChange = { upAnalytics = it },
            label = { Text("Analytics token (optional, one year)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Muted("Optional, and it replaces the daily login. Create it on Upstox's Developer Apps page (Analytics tab, Generate " +
            "Token) and paste it here once. It lasts a year and only reads prices; it can't place orders.", 12)
        OutlinedButton(
            onClick = {
                busy = true
                scope.launch {
                    val err = withContext(Dispatchers.IO) { Upstox.saveAnalytics(ctx, upAnalytics) }
                    busy = false
                    msg = if (err.isEmpty()) "Analytics token saved. Prices now use it." else err
                    if (err.isEmpty()) upAnalytics = ""
                }
            },
            enabled = !busy && upAnalytics.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save analytics token") }
    }

    Muted(if (isFyers) Fyers.status(ctx) else Upstox.status(ctx), 12)
    Button(
        onClick = {
            save()
            msg = ""
            loginUrl = if (isFyers) Fyers.loginUrl(ctx) else Upstox.loginUrl(ctx)
        },
        enabled = !busy && appKey.isNotBlank() && appSecret.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = AccentFill),
    ) { Text(if (busy) "Connecting…" else "Log in to $broker") }

    if (isFyers && Fyers.canRenew(ctx)) {
        OutlinedTextField(value = fyPin, onValueChange = { fyPin = it.filter { c -> c.isDigit() }.take(6) },
            label = { Text("Fyers PIN (renews today's login)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        OutlinedButton(
            onClick = {
                busy = true
                scope.launch {
                    val err = withContext(Dispatchers.IO) { Fyers.renew(ctx, fyPin) }
                    busy = false
                    msg = if (err.isEmpty()) "Renewed the Fyers login for today." else err
                    if (err.isEmpty()) fyPin = ""
                }
            },
            enabled = !busy && fyPin.length >= 4,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Renew with PIN") }
    }

    OutlinedButton(
        onClick = {
            if (isFyers) Fyers.disconnect(ctx) else Upstox.disconnect(ctx)
            msg = "Disconnected from $broker. Prices come from ${if (isFyers) "Upstox, then Yahoo" else "Yahoo"}."
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Disconnect $broker") }

    if (msg.isNotEmpty()) Muted(msg, 12)

    loginUrl?.let { url ->
        LoginWindow(
            url = url,
            redirect = if (isFyers) Store.fyersRedirect(ctx) else Store.upstoxRedirect(ctx),
            onCode = { code ->
                loginUrl = null
                busy = true
                scope.launch {
                    val err = withContext(Dispatchers.IO) {
                        if (isFyers) Fyers.connect(ctx, code) else Upstox.connect(ctx, code)
                    }
                    busy = false
                    msg = if (err.isEmpty()) "Connected to $broker." else err
                }
            },
            onClose = { loginUrl = null; msg = "Login cancelled." },
        )
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun BrokerMenuItem(name: String, detail: String, selected: Boolean, onPick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(
                    name,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) AccentFill else MaterialTheme.colorScheme.onSurface,
                )
                Muted(detail, 12)
            }
        },
        trailingIcon = { if (selected) Text("✓", color = AccentFill, fontWeight = FontWeight.Bold) },
        onClick = onPick,
    )
}

/**
 * The broker's login page, shown inside the app. When the page redirects to the registered redirect URL with a code,
 * the code is passed on and the window closes. The redirect page itself never has to load.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWindow(url: String, redirect: String, onCode: (String) -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Cancel login") }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        var finished = false
                        fun captureCode(u: String?): Boolean {
                            if (finished || u == null || !u.startsWith(redirect)) return false
                            val uri = Uri.parse(u)
                            val code = uri.getQueryParameter("auth_code") ?: uri.getQueryParameter("code")
                            if (code.isNullOrBlank()) return false
                            finished = true
                            onCode(code)
                            return true
                        }
                        WebView(c).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                                    captureCode(request?.url?.toString())

                                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                                    if (captureCode(pageUrl)) view?.stopLoading()
                                }
                            }
                            loadUrl(url)
                        }
                    },
                )
            }
        }
    }
}
