package com.bws.trader.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * TradingView symbol. NSE stocks: TradingView writes M&M as M_M and BAJAJ-AUTO as BAJAJ_AUTO.
 * Commodities: the MCX continuous future (e.g. MCX:GOLD1!).
 */
fun tradingViewSymbol(symbol: String, global: Boolean = false): String {
    com.bws.trader.core.Commodities.get(symbol)?.let { return if (global) it.tvGlobal else it.tvMcx }
    return "NSE:" + symbol.replace('&', '_').replace('-', '_')
}

/** global = for commodities, the COMEX / NYMEX future (no sign-in needed) instead of MCX (TradingView sign-in needed). */
fun tradingViewUrl(symbol: String, global: Boolean = false) =
    "https://in.tradingview.com/chart/?symbol=" + Uri.encode(tradingViewSymbol(symbol, global)) + "&interval=15"

/** Opens the stock in the TradingView app if installed, otherwise in the browser. */
fun openInTradingView(ctx: Context, symbol: String) {
    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tradingViewUrl(symbol))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * TradingView's own chart page inside the app (not the embeddable widget, which doesn't allow NSE symbols
 * and falls back to Apple). Sign in once here to use your layouts and indicators, including the BWS indicator.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun TradingViewChart(symbol: String, global: Boolean = false) {
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(560.dp),
        factory = { c ->
            WebView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    // Stay inside the app for web pages; ignore "open in app" links (intent:, market:, tradingview:).
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val scheme = request.url.scheme ?: return true
                        return scheme != "http" && scheme != "https"
                    }
                }
                // Let the chart get pan/zoom gestures instead of the page scrolling.
                setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
                loadUrl(tradingViewUrl(symbol, global))
                tag = "$symbol|$global"
            }
        },
        update = { w ->
            if (w.tag != "$symbol|$global") {
                w.tag = "$symbol|$global"
                w.loadUrl(tradingViewUrl(symbol, global))
            }
        },
    )
}
