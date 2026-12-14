package com.networkmonitor.app

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

internal object WifiJoinQr {
    fun payload(ssid: String, password: String): String =
        "WIFI:T:WPA;S:${escape(ssid)};P:${escape(password)};;"

    fun create(access: HotspotAccess, size: Int): Bitmap {
        val matrix = QRCodeWriter().encode(
            payload(access.ssid, access.password), BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    }

    private fun escape(text: String): String = buildString {
        for (character in text) {
            if (character in "\\;,:\"") append('\\')
            append(character)
        }
    }
}
