package com.networkmonitor.app

import android.content.SharedPreferences

internal enum class BudgetAction { SLOW, PAUSE }

internal data class HotspotLimits(
    val lteKbps: Int = 1000,
    val lowerKbps: Int = 500,
    val uploadKbps: Int = 0,
    val budgetMb: Int = 0,
    val budgetAction: BudgetAction = BudgetAction.SLOW,
) {
    val budgetBytes get() = budgetMb * 1_000_000L
}

internal fun SharedPreferences.hotspotLimits(): HotspotLimits = HotspotLimits(
    lteKbps = getInt("sharing_rate", 1000).coerceIn(100, 100_000),
    lowerKbps = getInt("sharing_lower_rate", 500).coerceIn(100, 100_000),
    uploadKbps = getInt("sharing_upload_rate", 0).coerceIn(0, 100_000),
    budgetMb = getInt("sharing_budget_mb", 0).coerceIn(0, 100_000),
    budgetAction = BudgetAction.entries.getOrElse(getInt("sharing_budget_action", 0)) { BudgetAction.SLOW },
)

internal enum class HotspotMode {
    TURN_OFF, LIMIT_SPEED;

    fun decide(fallback: Connection, stable5g: Boolean, limits: HotspotLimits, usedBytes: Long): HotspotDecision {
        if (stable5g) return HotspotDecision(true)
        if (this == TURN_OFF) return HotspotDecision(false)
        val reachedBudget = limits.budgetBytes > 0 && usedBytes >= limits.budgetBytes
        if (reachedBudget && limits.budgetAction == BudgetAction.PAUSE) {
            return HotspotDecision(false, budgetReached = true)
        }
        val download = if (fallback == Connection.LTE) limits.lteKbps else limits.lowerKbps
        if (reachedBudget) {
            return HotspotDecision(
                true,
                (download / 4).coerceIn(1, 250),
                if (limits.uploadKbps == 0) 250 else (limits.uploadKbps / 4).coerceIn(1, 250),
                budgetReached = true,
            )
        }
        return HotspotDecision(true, download, limits.uploadKbps)
    }
}

internal data class HotspotDecision(
    val enabled: Boolean,
    val downloadKbps: Int = 0,
    val uploadKbps: Int = 0,
    val budgetReached: Boolean = false,
)
