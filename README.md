# BWS Trader (Android) - paper trading app

Watchlist with live BUY NOW / WAIT / SELL NOW signals, stock charts, paper Buy/Sell,
F&O (all NSE stock and index futures and options), option chain, orders, positions with live P&L,
funds, and phone notifications.
Virtual money only. No real orders are placed. Not investment advice.

## Easiest: build the APK on GitHub (no Android Studio needed)
1. Create a new repository on github.com (Private is fine).
2. On the repo page click **Add file > Upload files**, drag in everything inside the `BWSTrader` folder
   (including the hidden `.github` folder), and click **Commit changes**.
   Tip: if the `.github` folder doesn't upload, create the file `.github/workflows/build-apk.yml` with
   **Add file > Create new file** and paste its contents.
3. Open the **Actions** tab. The "Build APK" run takes about 5-10 minutes.
4. When it shows a green tick, open the run and download **BWS-Trader-APK** under Artifacts (a zip with app-debug.apk).
5. Copy the APK to your phone and install it (allow "Install unknown apps").
If the run shows a red cross, open it, copy the error text, and send it to Claude to fix.

### Updating the app
Every build is signed with the same key (`app/bws-shared.jks`) and gets a higher version number, so a new APK
installs over the old one and keeps your watchlists and paper trades. (One-time exception: the first build with
this key needs one last uninstall of the older app.) Keep this key in the project; if it's lost or changed, the
next update needs an uninstall again. Because the repository is public, consider making it Private
(Settings > General) so nobody else can sign apps with this key.

## Or build the APK with Android Studio (about 30 minutes, mostly downloads)
1. Install **Android Studio** (free): https://developer.android.com/studio
2. Unzip `BWSTrader.zip`. In Android Studio choose **Open** and select the `BWSTrader` folder.
3. Wait for **Gradle sync** to finish (bottom bar). The first time it downloads the Android SDK
   and libraries. If it offers to install a missing SDK platform, click Install.
   If it suggests upgrading the Android Gradle Plugin, you can skip that.
4. Menu **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.
   When it finishes, click **locate**. The file is `app/build/outputs/apk/debug/app-debug.apk`.
5. Send the APK to your phone (USB cable, Google Drive, or WhatsApp to yourself), tap it, and allow
   "Install unknown apps" when Android asks.
   (Or plug in the phone with USB debugging on and press the green Run button.)

## First run on the phone
- Allow notifications.
- Type in the Watchlist search box to find any of the ~2,300 NSE stocks by symbol or company name
  (the list downloads from NSE automatically and refreshes weekly). Tap a result for its chart and
  orders, or + to add it to the watchlist (up to 100 stocks).
- Phone Settings > Apps > BWS Trader > Battery > **Unrestricted** so background checks run on time.
- Tap refresh on the Watchlist. Add stocks with their NSE symbol (e.g. WIPRO, TATAMOTORS).

## How it trades (paper)
- Signals on 15-minute candles, same rules as the TradingView indicator and Python bot
  (6 checks, 4 needed). Checked every minute while the app is open, about every 15 minutes in the background.
- Auto paper-trades new BUY/SELL signals (can be switched off in Settings); you can also tap BUY / SELL yourself.
- Stop-loss 1.5 x ATR, target 2 x risk, 1% risk per trade, max 5 positions, no new trades after 2:45 PM,
  square-off at 3:15 PM, stops for the day after a 2% loss. Costs and slippage included.

## Multiple watchlists
- Tabs at the top of the Watchlist: **1 My list**, **2 Buy now: Stocks ⚡**, **3 Buy now: Options ⚡**, **4** and **5** (your extra lists).
- Lists 2 and 3 fill themselves after every 15-minute candle (also in the background): every stock where a BUY signal
  fired in the latest session and is still in force. List 2 scans the Nifty 200 (or 100 / 500 in Settings);
  list 3 scans all F&O stocks plus NIFTY and BANKNIFTY and suggests the at-the-money CE to buy (estimated premium).
- Each scan downloads roughly 4-10 MB, so Wi-Fi is best. Turn it off in Account > Settings.

## List 6: MCX commodities (F&O in rupees)
- GOLD, GOLDM, SILVER, SILVERM, CRUDEOIL, CRUDEOILM, NATURALGAS, NATGASMINI, COPPER, ALUMINIUM with live signals.
- Prices are ESTIMATED in rupees: global future (COMEX/NYMEX) × live USD/INR × MCX unit (₹/10 g, ₹/kg, ₹/barrel,
  ₹/mmBtu) × typical duty premium. Tap **Calibrate to MCX price** on a commodity once and enter the MCX price from
  your broker; the app then tracks that level (big and mini contracts share one calibration).
- Trade futures (lots, ~20% margin) or options (bought CE / PE, estimated premiums) on paper, 9 AM - 11:15 PM;
  no new auto trades after 11 PM; MCX positions square off at 11:15 PM (NSE ones still at 3:15 PM).
- Lot sizes and expiry dates follow MCX's usual contract rules but are approximate: check them with your broker.
- Add a commodity to list 1, 4 or 5 (+ Watchlist on its screen) to let the bot trade its signals automatically.

## Strategy versions (Account > Settings)
Automatic trades follow the strategy you pick (same letters as `india_stocks_analyzer.py --compare`):
A current rules · B trend filter (stock and NIFTY above their 200-candle average) · C trend + beats NIFTY over ~5 sessions ·
D trailing stop (no fixed target, stop trails 2.5× ATR) · E trend + strength + trailing. Default A. The stock screen shows
whether the chosen strategy would allow an automatic trade right now. Manual Buy/Sell is never blocked.

## Strategies F, G and H
- **F · A+ only:** E, plus all 6 points must agree, volume must be above average, and the price must be within 10% of the 52-week high. Uses the trailing stop.
- **G · High win-rate:** C entries with a quick target at half the stop distance.
- **H:** F's A+ entries with G's quick target.

5-year test (daily candles, F&O stocks):

| Version | Win rate | Notes |
|---|---|---|
| F | 42% | only 50 trades |
| G | ~70% | almost no profit after costs |
| H | 64% | lost money |
| E | 35% | best reliable profit |

Switch any time in Account › Settings. The choice applies to new trades.

## Swing mode (Account > Settings)
Turn on **Swing mode for shares** to trade shares the way the 5-year test did, on daily candles:
- Each trading morning after 9:15, the app checks yesterday's completed daily candle of every stock in your lists 1, 4 and 5.
- A daily BUY that passes your strategy (E recommended: trend + 3-month strength vs NIFTY) buys at the morning price.
- A daily SELL exits. With D or E the stop trails 2.5× the daily ATR below the close and never moves down.
- Stops are still checked live during the day. Swing positions are not squared off at 3:15 and show a SWING tag.
- Delivery charges ≈ 0.25% per round trip. Long only. F&O and MCX stay intraday.
- Your own share buys become swing positions too, with the stop set from the daily ATR.

## Trade plan and "Buy at" orders
- Every stock screen shows a plan: **Buy at** (half an ATR below now), **Sell at** (target, 2× the risk) and
  **Stop-loss**, with % moves and profit per share or per lot. Lists 2 and 3 show Buy at → Sell at too.
- In the order box choose **Buy at price** (limit, pre-filled with the plan's entry) or **Market now**.
  A limit order waits under Orders → Open orders and fills only if the price reaches it that day (no slippage);
  otherwise it's cancelled at square-off (3:15 PM NSE, 11:15 PM MCX). Cancel it any time.

## Signals: BUY NOW / HOLD / SELL NOW / STAY OUT / WAIT
- **BUY NOW**: a buy signal fired on the last closed 15-min candle. **HOLD**: an earlier BUY is still in force.
- **SELL NOW**: a sell signal just fired. **STAY OUT**: an earlier SELL is still in force. **WAIT**: no signal yet.
- The stock chart shows ▲ BUY and ▼ SELL markers where signals fired, and a band along the bottom:
  green = HOLD period, red = STAY OUT period.
- Paper positions also close as soon as the live price crosses the stop-loss or target (not only at candle close).

## F&O
- **F&O tab**: every NSE F&O stock and index with lot size and expiries, from NSE's daily F&O file
  (downloads automatically; tap **Update** to refresh). Tap a name for chart, option chain and orders; + adds it to the watchlist.
- **Trade as Shares / Futures / Options** on each F&O stock. Futures: BUY/SELL 1+ lots of the near-month
  contract. Options: BUY CE (bullish) or BUY PE (bearish) at the money, next expiry (skips expiry-day contracts).
- **Settings > F&O** decides how signals auto-trade F&O names (Shares, Futures or Options). NIFTY and BANKNIFTY
  trade as futures or options. Other indices are listed but have no live price feed yet.
- **Option chain**: NSE previous-day settlement price and OI per strike, plus an estimated premium now.
- **Important**: live option premiums are ESTIMATES (Black-Scholes with the stock's recent volatility) until a
  broker feed is connected. Real premiums, especially near expiry or around events, will differ.
  Futures use the stock/index price (the real future trades slightly above or below it).
- Stop-loss and target for futures and options are measured on the stock/index price.

## Where things live
- `core/` signal maths, paper engine, F&O file parser and option pricing (pure Kotlin; share trading verified identical to the Python version)
- `data/NseFno.kt` downloads NSE's F&O file
- `data/Yahoo.kt` price feed - replace with your broker's API for real live data
- `data/Runner.kt` refresh cycle, notifications, background worker
- `ui/` screens
