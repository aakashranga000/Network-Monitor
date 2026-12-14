package com.networkmonitor.app

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

internal enum class Connection(val title: Int, val detail: Int) {
    FIVE_G_SA(R.string.network_sa, R.string.network_sa_detail),
    FIVE_G_NSA(R.string.network_nsa, R.string.network_nsa_detail),
    LTE(R.string.network_lte, R.string.network_lte_detail),
    THREE_G(R.string.network_3g, R.string.network_mobile_detail),
    TWO_G(R.string.network_2g, R.string.network_mobile_detail),
    WIFI(R.string.network_wifi, R.string.network_wifi_detail),
    OTHER(R.string.network_other, R.string.network_other_detail),
    UNKNOWN(R.string.network_unknown, R.string.network_unknown_detail),
    UNKNOWN_MOBILE(R.string.network_unknown_mobile, R.string.network_unknown_mobile_detail),
    OFFLINE(R.string.network_offline, R.string.network_offline_detail);

    fun allowsInternet(allowWifi: Boolean): Boolean =
        this == FIVE_G_SA || this == FIVE_G_NSA || (this == WIFI && allowWifi)

    companion object {
        @Suppress("DEPRECATION")
        fun mobile(type: Int, override: Int): Connection = when (type) {
            TelephonyManager.NETWORK_TYPE_NR -> FIVE_G_SA
            TelephonyManager.NETWORK_TYPE_LTE -> when (override) {
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> FIVE_G_NSA
                else -> LTE
            }
            TelephonyManager.NETWORK_TYPE_UMTS,
            TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_EHRPD,
            TelephonyManager.NETWORK_TYPE_TD_SCDMA -> THREE_G
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_IDEN,
            TelephonyManager.NETWORK_TYPE_GSM -> TWO_G
            else -> UNKNOWN_MOBILE
        }
    }
}
