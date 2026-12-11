package com.bws.trader.core

/**
 * Commodities shown in list 6. Prices are the global futures MCX follows (COMEX / NYMEX, in US dollars),
 * because free sources don't carry MCX itself. Direction tracks MCX; the rupee price on MCX differs.
 */
data class Commodity(
    val symbol: String,      // internal symbol used in the app
    val name: String,
    val yahoo: String,       // Yahoo Finance ticker
    val unit: String,
    val tvGlobal: String,    // TradingView symbol for the embedded chart
    val tvMcx: String,       // TradingView MCX continuous future (for the TradingView app)
)

object Commodities {
    val ALL = listOf(
        Commodity("GOLD-USD", "Gold", "GC=F", "USD / oz", "COMEX:GC1!", "MCX:GOLD1!"),
        Commodity("SILVER-USD", "Silver", "SI=F", "USD / oz", "COMEX:SI1!", "MCX:SILVER1!"),
        Commodity("CRUDE-USD", "Crude oil", "CL=F", "USD / barrel", "NYMEX:CL1!", "MCX:CRUDEOIL1!"),
        Commodity("NATGAS-USD", "Natural gas", "NG=F", "USD / mmBtu", "NYMEX:NG1!", "MCX:NATURALGAS1!"),
        Commodity("COPPER-USD", "Copper", "HG=F", "USD / lb", "COMEX:HG1!", "MCX:COPPER1!"),
        Commodity("ALUMINIUM-USD", "Aluminium", "ALI=F", "USD / tonne", "COMEX:ALI1!", "MCX:ALUMINIUM1!"),
    )
    private val bySymbol = ALL.associateBy { it.symbol }
    fun get(symbol: String): Commodity? = bySymbol[symbol]
    fun isCommodity(symbol: String) = symbol in bySymbol
}
