package com.bws.trader.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * MCX commodity contracts. Free sources don't carry MCX prices, so the rupee price is ESTIMATED from the
 * global futures MCX follows: USD price × USD/INR × unit conversion × typical duty premium × your calibration.
 * Lot sizes and expiry rules are standard MCX values; check them against your broker.
 */
data class Commodity(
    val symbol: String,          // MCX symbol, e.g. GOLD, GOLDM
    val name: String,
    val base: String,            // shared price series: minis use the same price as the big contract
    val yahoo: String,           // Yahoo ticker of the global future (USD)
    val unit: String,            // MCX quote unit
    val usdToUnit: Double,       // multiply USD price by this (and by USD/INR) to get the MCX unit
    val premium: Double,         // typical MCX premium over landed global price (import duty etc.)
    val lotUnits: Int,           // quote units per lot (P&L per ₹1 move = lotUnits)
    val lotText: String,
    val expiryMonths: Set<Int>?, // futures contract months (null = every month)
    val expiryDay: Int,          // calendar day of expiry; 0 = last day of month
    val tvGlobal: String,        // TradingView global price chart that shows without signing in (OANDA where available)
    val tvMcx: String,
)

object Commodities {
    private const val OZ_G = 31.1035
    private const val LB_PER_KG = 2.20462

    val ALL = listOf(
        Commodity("GOLD", "Gold", "GOLD", "GC=F", "₹ / 10 g", 10 / OZ_G, 1.06, 100, "1 kg",
            setOf(2, 4, 6, 8, 10, 12), 5, "OANDA:XAUUSD", "MCX:GOLD1!"),
        Commodity("GOLDM", "Gold Mini", "GOLD", "GC=F", "₹ / 10 g", 10 / OZ_G, 1.06, 10, "100 g",
            null, 5, "OANDA:XAUUSD", "MCX:GOLDM1!"),
        Commodity("SILVER", "Silver", "SILVER", "SI=F", "₹ / kg", 1000 / OZ_G, 1.06, 30, "30 kg",
            setOf(3, 5, 7, 9, 12), 5, "OANDA:XAGUSD", "MCX:SILVER1!"),
        Commodity("SILVERM", "Silver Mini", "SILVER", "SI=F", "₹ / kg", 1000 / OZ_G, 1.06, 5, "5 kg",
            setOf(2, 4, 6, 8, 11), 5, "OANDA:XAGUSD", "MCX:SILVERM1!"),
        Commodity("CRUDEOIL", "Crude Oil", "CRUDEOIL", "CL=F", "₹ / barrel", 1.0, 1.0, 100, "100 barrels",
            null, 19, "OANDA:WTICOUSD", "MCX:CRUDEOIL1!"),
        Commodity("CRUDEOILM", "Crude Oil Mini", "CRUDEOIL", "CL=F", "₹ / barrel", 1.0, 1.0, 10, "10 barrels",
            null, 19, "OANDA:WTICOUSD", "MCX:CRUDEOILM1!"),
        Commodity("NATURALGAS", "Natural Gas", "NATURALGAS", "NG=F", "₹ / mmBtu", 1.0, 1.0, 1250, "1,250 mmBtu",
            null, 26, "OANDA:NATGASUSD", "MCX:NATURALGAS1!"),
        Commodity("NATGASMINI", "Natural Gas Mini", "NATURALGAS", "NG=F", "₹ / mmBtu", 1.0, 1.0, 250, "250 mmBtu",
            null, 26, "OANDA:NATGASUSD", "MCX:NATGASMINI1!"),
        Commodity("COPPER", "Copper", "COPPER", "HG=F", "₹ / kg", LB_PER_KG, 1.0, 2500, "2,500 kg",
            null, 0, "OANDA:XCUUSD", "MCX:COPPER1!"),
        Commodity("ALUMINIUM", "Aluminium", "ALUMINIUM", "ALI=F", "₹ / kg", 0.001, 1.0, 5000, "5 tonnes",
            null, 0, "COMEX:ALI1!", "MCX:ALUMINIUM1!"),
    )
    private val bySymbol = ALL.associateBy { it.symbol }
    /** Symbols from the earlier USD-only version of list 6. */
    private val legacy = mapOf("GOLD-USD" to "GOLD", "SILVER-USD" to "SILVER", "CRUDE-USD" to "CRUDEOIL",
        "NATGAS-USD" to "NATURALGAS", "COPPER-USD" to "COPPER", "ALUMINIUM-USD" to "ALUMINIUM")

    fun get(symbol: String): Commodity? = bySymbol[symbol]
    fun isCommodity(symbol: String) = symbol in bySymbol
    fun migrate(symbol: String) = legacy[symbol] ?: symbol

    /** USD → MCX rupee price factor. calibration = your adjustment (1.0 = none). */
    fun inrFactor(c: Commodity, usdInr: Double, calibration: Double = 1.0) = usdInr * c.usdToUnit * c.premium * calibration

    /** Candles of the global future converted to estimated MCX rupee prices. */
    fun toInr(candles: List<Candle>, factor: Double) =
        candles.map { Candle(it.time, it.open * factor, it.high * factor, it.low * factor, it.close * factor, it.volume) }

    /** Approximate futures expiries (next 3) from MCX's usual rules; weekends move to the Friday before. */
    fun futExpiries(c: Commodity, today: LocalDate, count: Int = 3): List<String> {
        val out = ArrayList<String>()
        var ym = YearMonth.from(today)
        var guard = 0
        while (out.size < count && guard++ < 36) {
            if (c.expiryMonths == null || ym.monthValue in c.expiryMonths) {
                val d = businessDayOnOrBefore(if (c.expiryDay == 0) ym.atEndOfMonth() else ym.atDay(c.expiryDay))
                if (d.isAfter(today)) out += d.toString()
            }
            ym = ym.plusMonths(1)
        }
        return out
    }

    /** Options on MCX futures expire a few business days before the future: approximated as 3 business days earlier. */
    fun optExpiries(c: Commodity, today: LocalDate): List<String> =
        futExpiries(c, today, 4).map { LocalDate.parse(it) }.map { var d = it; repeat(3) { d = prevBusinessDay(d) }; d }
            .filter { it.isAfter(today) }.take(3).map { it.toString() }

    private fun businessDayOnOrBefore(d0: LocalDate): LocalDate {
        var d = d0
        while (d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY) d = d.minusDays(1)
        return d
    }

    private fun prevBusinessDay(d0: LocalDate): LocalDate = businessDayOnOrBefore(d0.minusDays(1))

    /** F&O details for a commodity, so it trades through the same futures/options screens as NSE F&O. */
    fun underlying(symbol: String, price: Double, today: LocalDate): FnoUnderlying? {
        val c = get(symbol) ?: return null
        return FnoUnderlying(symbol, isIndex = false, lotSize = c.lotUnits, futExpiries = futExpiries(c, today),
            optExpiries = optExpiries(c, today), underlyingPx = price, chain = emptyList(), isCommodity = true)
    }
}
