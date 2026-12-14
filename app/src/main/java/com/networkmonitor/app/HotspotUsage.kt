package com.networkmonitor.app

import android.content.Context
import java.time.LocalDate

internal data class UsageToday(val day: LocalDate, val total: Long = 0, val below5g: Long = 0) {
    fun forDay(today: LocalDate): UsageToday = if (day == today) this else UsageToday(today)

    fun add(bytes: Int, metered: Boolean): UsageToday = copy(
        total = total + bytes,
        below5g = below5g + if (metered) bytes else 0,
    )
}

internal class HotspotUsage(context: Context) {
    private val data = context.getSharedPreferences("hotspot_usage", Context.MODE_PRIVATE)
    private var current = load()

    @Synchronized
    fun snapshot(): UsageToday {
        current = current.forDay(LocalDate.now())
        return current
    }

    @Synchronized
    fun record(bytes: Int, metered: Boolean, limit: Long): Boolean {
        val before = snapshot()
        current = before.add(bytes, metered)
        return limit > 0 && before.below5g < limit && current.below5g >= limit
    }

    @Synchronized
    fun checkpoint(): UsageToday {
        val value = snapshot()
        data.edit().putString("day", value.day.toString()).putLong("total", value.total)
            .putLong("below_5g", value.below5g).apply()
        return value
    }

    private fun load(): UsageToday {
        val today = LocalDate.now()
        if (data.getString("day", null) != today.toString()) return UsageToday(today)
        return UsageToday(today, data.getLong("total", 0), data.getLong("below_5g", 0))
    }
}
