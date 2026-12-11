package com.bws.trader.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.content.Context

/** TradingView symbol for an NSE symbol (TradingView writes M&M as M_M and BAJAJ-AUTO as BAJAJ_AUTO). */
fun tradingViewSymbol(symbol: String, forApp: Boolean = false): String {
    com.bws.trader.core.Commodities.get(symbol)?.let { return if (forApp) it.tvMcx else it.tvGlobal }
    return "NSE:" + symbol.replace('&', '_').replace('-', '_')
}

/** Opens the stock in the TradingView app if installed, otherwise in the browser. */
fun openInTradingView(ctx: Context, symbol: String) {
    val url = "https://in.tradingview.com/chart/?symbol=" + Uri.encode(tradingViewSymbol(symbol, forApp = true))
    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun widgetHtml(symbol: String, dark: Boolean): String {
    val config = """
        {"autosize": true, "symbol": "${tradingViewSymbol(symbol)}", "interval": "15",
         "timezone": "Asia/Kolkata", "theme": "${if (dark) "dark" else "light"}", "style": "1", "locale": "en",
         "allow_symbol_change": true, "hide_side_toolbar": false, "calendar": false,
         "studies": ["STD;RSI", "STD;MACD"], "support_host": "https://www.tradingview.com"}
    """.trimIndent()
    return """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;padding:0;height:100%;background:${if (dark) "#131722" else "#ffffff"}}</style>
        </head><body>
        <div class="tradingview-widget-container" style="height:100%;width:100%">
          <div class="tradingview-widget-container__widget" style="height:100%;width:100%"></div>
          <script type="text/javascript" src="https://s3.tradingview.com/external-embedding/embed-widget-advanced-chart.js" async>
          $config
          </script>
        </div>
        </body></html>
    """.trimIndent()
}

/** TradingView's free Advanced Chart widget (delayed NSE data; custom Pine scripts can't be added to widgets). */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TradingViewChart(symbol: String) {
    val dark = isSystemInDarkTheme()
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(460.dp),
        factory = { c ->
            WebView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = WebViewClient()
                webChromeClient = WebChromeClient()
                // Let the chart get pan/zoom gestures instead of the page scrolling.
                setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
                loadDataWithBaseURL("https://www.tradingview.com/", widgetHtml(symbol, dark), "text/html", "utf-8", null)
                tag = symbol
            }
        },
        update = { w ->
            if (w.tag != symbol) {
                w.tag = symbol
                w.loadDataWithBaseURL("https://www.tradingview.com/", widgetHtml(symbol, dark), "text/html", "utf-8", null)
            }
        },
    )
}
