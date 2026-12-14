package com.networkmonitor.app

import android.content.SharedPreferences

internal const val HOTSPOT_NAME = "sharing_name"
internal const val HOTSPOT_PASSWORD = "sharing_password"
internal const val DIRECT_PREFIX = "DIRECT-NM-"

internal data class HotspotCredentials(val name: String, val password: String) {
    val networkName: String get() = DIRECT_PREFIX + name

    fun validName(): Boolean = name.isNotBlank() &&
        name.none { it.isISOControl() || it in '\u2028'..'\u2029' } &&
        Charsets.UTF_8.newEncoder().canEncode(name) && networkName.toByteArray(Charsets.UTF_8).size <= 32

    fun validPassword(): Boolean = password.length in 8..63 && password.all { it in ' '..'~' }
}

internal fun SharedPreferences.hotspotCredentials() = HotspotCredentials(
    getString(HOTSPOT_NAME, null).orEmpty(), getString(HOTSPOT_PASSWORD, null).orEmpty(),
)
