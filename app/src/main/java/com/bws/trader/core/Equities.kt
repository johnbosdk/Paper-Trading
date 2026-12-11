package com.bws.trader.core

/** One NSE-listed security from NSE's EQUITY_L.csv. */
data class Equity(val symbol: String, val name: String, val series: String)

object EquityParser {
    /** Parses NSE's EQUITY_L.csv (columns: SYMBOL, NAME OF COMPANY, SERIES, ... ; headers may have spaces). */
    fun parse(csv: String): List<Equity> {
        val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
        require(lines.isNotEmpty()) { "Empty stock list" }
        val header = splitCsv(lines[0]).map { it.trim().uppercase() }
        val cSym = header.indexOf("SYMBOL")
        val cName = header.indexOf("NAME OF COMPANY")
        val cSer = header.indexOf("SERIES")
        require(cSym >= 0 && cName >= 0) { "Unexpected stock list format" }
        return lines.drop(1).mapNotNull { line ->
            val f = splitCsv(line)
            if (f.size <= maxOf(cSym, cName)) return@mapNotNull null
            val sym = f[cSym].trim().uppercase()
            if (sym.isEmpty()) null else Equity(sym, f[cName].trim(), if (cSer >= 0 && cSer < f.size) f[cSer].trim() else "")
        }.distinctBy { it.symbol }.sortedBy { it.symbol }
    }

    /** Search by symbol or company name: exact symbol first, then symbols starting with the text, then names containing it. */
    fun search(all: List<Equity>, query: String, limit: Int = 25): List<Equity> {
        val q = query.trim().uppercase()
        if (q.isEmpty()) return emptyList()
        val exact = all.filter { it.symbol == q }
        val starts = all.filter { it.symbol != q && it.symbol.startsWith(q) }
        val names = all.filter { !it.symbol.startsWith(q) && it.name.uppercase().contains(q) }
        return (exact + starts + names).take(limit)
    }

    private fun splitCsv(line: String): List<String> {
        if ('"' !in line) return line.split(',')
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false
        for (ch in line) when {
            ch == '"' -> q = !q
            ch == ',' && !q -> { out.add(sb.toString()); sb.setLength(0) }
            else -> sb.append(ch)
        }
        out.add(sb.toString())
        return out
    }
}
