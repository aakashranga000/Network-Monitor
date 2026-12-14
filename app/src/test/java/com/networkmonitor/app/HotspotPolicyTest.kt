package com.networkmonitor.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class HotspotPolicyTest {
    @Test
    fun turningOffStopsOnlyTheHotspotBelow5g() {
        val mode = HotspotMode.TURN_OFF
        assertEquals(HotspotDecision(true), mode.decide(Connection.FIVE_G_SA, true, HotspotLimits(), 0))
        assertEquals(HotspotDecision(false), mode.decide(Connection.LTE, false, HotspotLimits(), 0))
        assertEquals(HotspotDecision(false), mode.decide(Connection.UNKNOWN_MOBILE, false, HotspotLimits(), 0))
        assertEquals(HotspotDecision(true), mode.decide(Connection.FIVE_G_NSA, true, HotspotLimits(), 0))
    }

    @Test
    fun limitingKeepsTheHotspotAndChangesTheDownloadRate() {
        val mode = HotspotMode.LIMIT_SPEED
        val limits = HotspotLimits(lteKbps = 2000, lowerKbps = 500, uploadKbps = 250)
        assertEquals(HotspotDecision(true), mode.decide(Connection.FIVE_G_SA, true, limits, 0))
        assertEquals(HotspotDecision(true, 2000, 250), mode.decide(Connection.LTE, false, limits, 0))
        assertEquals(HotspotDecision(true, 500, 250), mode.decide(Connection.THREE_G, false, limits, 0))
        assertEquals(HotspotDecision(true, 500, 250), mode.decide(Connection.UNKNOWN, false, limits, 0))
        assertEquals(HotspotDecision(true), mode.decide(Connection.FIVE_G_NSA, true, limits, 0))
    }

    @Test
    fun exactBudgetThresholdSlowsOrPausesOnlyBelow5g() {
        val mode = HotspotMode.LIMIT_SPEED
        val limits = HotspotLimits(lteKbps = 1000, lowerKbps = 500, budgetMb = 100)
        val bytes = limits.budgetBytes
        assertEquals(HotspotDecision(true, 1000), mode.decide(Connection.LTE, false, limits, bytes - 1))
        assertEquals(HotspotDecision(true, 250, 250, true), mode.decide(Connection.LTE, false, limits, bytes))
        val pause = limits.copy(budgetAction = BudgetAction.PAUSE)
        assertEquals(HotspotDecision(false, budgetReached = true), mode.decide(Connection.LTE, false, pause, bytes))
        assertEquals(HotspotDecision(true), mode.decide(Connection.LTE, true, pause, bytes))
    }

    @Test
    fun usageSeparatesBelow5gBytesAndResetsOnTheNextLocalDay() {
        val day = LocalDate.of(2026, 12, 11)
        val totals = UsageToday(day).add(200, false).add(50, true)
        assertEquals(UsageToday(day, 250, 50), totals.forDay(day))
        assertEquals(UsageToday(day.plusDays(1)), totals.forDay(day.plusDays(1)))
    }

    @Test
    fun recoveryRestartsItsTimerAfterEveryDowngrade() {
        var now = 100L
        val gate = FiveGRecovery { now }
        assertEquals(3000L, gate.remainingMillis(true, 3))
        now += 1000
        assertEquals(2000L, gate.remainingMillis(true, 3))
        assertEquals(0L, gate.remainingMillis(false, 3))
        assertEquals(3000L, gate.remainingMillis(true, 3))
        now += 3000
        assertEquals(0L, gate.remainingMillis(true, 3))
    }
}
