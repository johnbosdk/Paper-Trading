package com.bws.trader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    @Test fun signalFiresOnlyWhenItChanges() {
        assertEquals(true to false, Indicators.lastEvents(intArrayOf(0, -1, 0, 1)))
        assertEquals(false to false, Indicators.lastEvents(intArrayOf(1, 0, 1)))
        assertEquals(false to true, Indicators.lastEvents(intArrayOf(1, 1, -1)))
    }

    @Test fun stopLossClosesLongWithLoss() {
        val eng = PaperEngine(EngineConfig())
        val st = EngineState()
        val t0 = 1_796_000_000L
        assertTrue(eng.open(st, "TEST", "LONG", 100.0, 2.0, t0, t0, "manual"))
        val p = st.positions.getValue("TEST")
        assertEquals(97.05, p.sl, 0.01)          // entry 100.05 - 1.5 x ATR 2
        eng.close(st, "TEST", p.sl, t0 + 900, "stop-loss")
        assertEquals(1, st.trades.size)
        assertTrue(st.trades[0].net < 0)
        assertEquals(2, st.orders.size)
    }

    @Test fun futuresAndOptions() {
        val eng = PaperEngine(EngineConfig())
        val st = EngineState()
        val t0 = java.time.LocalDate.parse("2026-12-11").atTime(11, 0).atZone(IST).toEpochSecond()
        assertTrue(eng.open(st, "RELIANCE", "LONG", 1285.0, 4.0, t0, t0, "manual", 1, Contract("FUT", 500, expiry = "2026-12-29")))
        assertEquals(500, st.positions.getValue("RELIANCE").qty)
        eng.close(st, "RELIANCE", 1295.0, t0 + 1800, "manual exit")
        assertTrue(st.trades.last().net > 0)
        val pe = Contract("OPT", 500, "PE", 1280.0, "2026-12-29", 0.25)
        assertTrue(eng.open(st, "RELIANCE", "SHORT", 1285.0, 4.0, t0, t0, "manual", 1, pe))
        val p = st.positions.getValue("RELIANCE")
        assertTrue(eng.unrealized(p, 1270.0, t0 + 3600) > 0)   // PE gains when the stock falls
    }

    @Test fun blackScholesTextbook() {
        assertEquals(10.4506, Pricing.blackScholes(100.0, 100.0, 1.0, 0.2, true, 0.05), 0.001)
        assertEquals(5.5735, Pricing.blackScholes(100.0, 100.0, 1.0, 0.2, false, 0.05), 0.001)
    }
}
