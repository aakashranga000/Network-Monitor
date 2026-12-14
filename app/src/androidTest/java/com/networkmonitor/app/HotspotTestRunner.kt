package com.networkmonitor.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.client.result.ResultParser
import com.google.zxing.client.result.WifiParsedResult
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis

class HotspotTestRunner : Instrumentation() {
    private var testAccessPoint = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        testAccessPoint = arguments?.getString("softap") == "true"
        start()
    }

    override fun onStart() {
        val results = Bundle()
        try {
            checkTurnOffPolicy()
            results.putString("turn_off", "5G SA on, LTE off, 5G NSA on")
            results.putString("download", verifySingleDownload())
            results.putString("upload", verifyCappedUpload())
            results.putString("wifi_qr", verifyWifiQr())
            if (testAccessPoint) results.putString("hotspot", verifyAccessPoint())
            results.putString("stream", "\nHotspot emulator checks passed\n")
            finish(Activity.RESULT_OK, results)
        } catch (error: Throwable) {
            results.putString("stream", "\n${error.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun checkTurnOffPolicy() {
        val actions = listOf(Connection.FIVE_G_SA, Connection.LTE, Connection.FIVE_G_NSA)
            .map { HotspotMode.TURN_OFF.decide(it, it.allowsInternet(false), HotspotLimits(), 0).enabled }
        check(actions == listOf(true, false, true))
    }

    private fun verifySingleDownload(): String {
        val loopback = InetAddress.getByName("127.0.0.1")
        val limiter = DownloadLimiter()
        ServerSocket(0, 1, loopback).use { origin ->
            val payload = ByteArray(250_000) { 77 }
            val writer = thread(isDaemon = true) {
                origin.accept().use { server ->
                    repeat(3) {
                        check(server.getInputStream().read() == 21)
                        server.getOutputStream().write(payload)
                    }
                }
            }
            HotspotProxy(loopback, 0, limiter) { Socket(loopback, origin.localPort) }.use { proxy ->
                Socket(loopback, proxy.port).use { client ->
                    client.soTimeout = 8_000
                    val input = client.getInputStream()
                    val output = client.getOutputStream()
                    output.write("CONNECT test.example:443 HTTP/1.1\r\nHost: test.example:443\r\n\r\n".toByteArray())
                    check(readHeader(input).startsWith("HTTP/1.1 200"))
                    val times = listOf(Connection.FIVE_G_SA, Connection.LTE, Connection.FIVE_G_NSA).map { connection ->
                        val decision = HotspotMode.LIMIT_SPEED.decide(connection, connection.allowsInternet(false), HotspotLimits(), 0)
                        limiter.setRate(decision.downloadKbps * 125)
                        measureTimeMillis {
                            output.write(21)
                            check(input.readNBytes(payload.size).contentEquals(payload))
                        }
                    }
                    check(times[1] >= 1_500) { "The LTE interval was not capped at 1 Mbps: $times" }
                    check(times[0] < times[1] / 2 && times[2] < times[1] / 2) { "The 5G intervals did not run faster: $times" }
                    writer.join(2_000)
                    check(!writer.isAlive)
                    return "Same proxy socket used for all three transfers. 5G SA ${times[0]} ms, LTE ${times[1]} ms, 5G NSA ${times[2]} ms"
                }
            }
        }
    }

    private fun verifyCappedUpload(): String {
        val loopback = InetAddress.getByName("127.0.0.1")
        val uploaded = AtomicLong()
        val upload = DownloadLimiter().apply { setRate(125_000) }
        val payload = ByteArray(250_000) { 54 }
        ServerSocket(0, 1, loopback).use { sink ->
            val reader = thread(isDaemon = true) {
                sink.accept().use { server ->
                    check(server.getInputStream().readNBytes(payload.size).contentEquals(payload))
                    server.getOutputStream().write(21)
                }
            }
            HotspotProxy(loopback, 0, DownloadLimiter(), upload, { uploaded.addAndGet(it.toLong()) }) {
                Socket(loopback, sink.localPort)
            }.use { proxy ->
                Socket(loopback, proxy.port).use { client ->
                    client.soTimeout = 8_000
                    val input = client.getInputStream()
                    val output = client.getOutputStream()
                    output.write("CONNECT test.example:443 HTTP/1.1\r\n\r\n".toByteArray())
                    check(readHeader(input).startsWith("HTTP/1.1 200"))
                    val elapsed = measureTimeMillis {
                        output.write(payload)
                        check(input.read() == 21)
                    }
                    check(elapsed >= 1500 && uploaded.get() >= payload.size) { "Upload cap or accounting failed" }
                    reader.join(2000)
                    return "250000 upload bytes counted and capped at 1 Mbps, ${elapsed} ms"
                }
            }
        }
    }

    private fun verifyWifiQr(): String {
        val access = HotspotAccess("Cafe;Study", "secret,with:punctuation", "192.168.1.1", 8899)
        val bitmap = WifiJoinQr.create(access, 300)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))
        val wifi = ResultParser.parseResult(decoded) as WifiParsedResult
        check(wifi.ssid == access.ssid && wifi.password == access.password)
        return "The generated QR decoded to the original Wi-Fi credentials"
    }

    private fun readHeader(input: InputStream): String {
        val header = StringBuilder()
        repeat(256) {
            val value = input.read()
            check(value != -1)
            header.append(value.toChar())
            if (header.endsWith("\r\n\r\n")) return header.toString()
        }
        error("Proxy response was too long")
    }

    private fun verifyAccessPoint(): String {
        val activity = startActivitySync(Intent(targetContext, HotspotActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val events = LinkedBlockingQueue<String>()
        lateinit var managed: ManagedHotspot
        val chosen = HotspotCredentials("Desk Test", "Managed-Test-52")
        runOnMainSync {
            managed = ManagedHotspot(targetContext, chosen, { error("Unexpected Internet connection") }, { access ->
                val event = when {
                    access == null -> "stopped"
                    access.ssid == chosen.networkName && access.password == chosen.password -> "started"
                    else -> "credentials changed"
                }
                events.offer(event)
            }, { events.offer(targetContext.getString(it)) })
        }
        try {
            val mode = HotspotMode.TURN_OFF
            val expected = mapOf(Connection.FIVE_G_SA to "started", Connection.LTE to "stopped", Connection.FIVE_G_NSA to "started")
            for ((connection, next) in expected) {
                runOnMainSync { managed.apply(mode.decide(connection, connection.allowsInternet(false), HotspotLimits(), 0)) }
                val event = events.poll(20, TimeUnit.SECONDS)
                check(event == next) { "Android access point expected $next on $connection, got $event" }
            }
            val budget = HotspotLimits(budgetMb = 100, budgetAction = BudgetAction.PAUSE)
            runOnMainSync { managed.apply(HotspotMode.LIMIT_SPEED.decide(Connection.LTE, false, budget, budget.budgetBytes)) }
            check(events.poll(20, TimeUnit.SECONDS) == "stopped") { "Android access point stayed on after hitting the budget" }
            runOnMainSync { managed.apply(HotspotMode.LIMIT_SPEED.decide(Connection.LTE, false, budget, 0)) }
            check(events.poll(20, TimeUnit.SECONDS) == "started") { "Android access point did not restart with a fresh budget" }
            return "The Android access point kept the chosen name and password through radio and budget cycles"
        } finally {
            runOnMainSync {
                managed.close()
                activity.finish()
            }
        }
    }
}
