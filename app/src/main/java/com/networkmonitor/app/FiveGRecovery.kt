package com.networkmonitor.app

internal const val RECOVERY_SECONDS = "five_g_recovery_seconds"
internal val RECOVERY_OPTIONS = listOf(0, 3, 5, 10)

internal class FiveGRecovery(private val uptimeMillis: () -> Long) {
    private var eligibleSince: Long? = null

    fun remainingMillis(on5g: Boolean, delaySeconds: Int): Long {
        if (!on5g) {
            eligibleSince = null
            return 0
        }
        val now = uptimeMillis()
        val since = eligibleSince ?: now.also { eligibleSince = it }
        return (delaySeconds * 1000L - (now - since)).coerceAtLeast(0)
    }
}
