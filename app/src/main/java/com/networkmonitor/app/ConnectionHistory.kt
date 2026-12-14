package com.networkmonitor.app

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

internal object ConnectionHistory {
    private const val EVENTS = "events"
    private const val MAX_EVENTS = 150

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("connection_history", Context.MODE_PRIVATE)

    @Synchronized
    fun record(context: Context, source: String, title: String, detail: String) {
        val prefs = preferences(context)
        val previous = read(prefs)
        val recent = (0 until previous.length()).asSequence()
            .mapNotNull(previous::optJSONObject).firstOrNull { it.optString("source") == source }
        if (recent != null && recent.optString("title") == title && recent.optString("detail") == detail) return
        val updated = JSONArray().put(
            JSONObject().put("source", source).put("title", title).put("detail", detail)
                .put("time", System.currentTimeMillis())
        )
        for (index in 0 until minOf(previous.length(), MAX_EVENTS - 1)) {
            previous.optJSONObject(index)?.let(updated::put)
        }
        prefs.edit().putString(EVENTS, updated.toString()).apply()
    }

    fun read(prefs: SharedPreferences): JSONArray =
        runCatching { JSONArray(prefs.getString(EVENTS, null) ?: "[]") }.getOrElse { JSONArray() }
}

class HistoryActivity : Activity() {
    private lateinit var entries: LinearLayout
    private lateinit var prefs: SharedPreferences
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = ConnectionHistory.preferences(this)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }
        scroll.addView(body)
        body.addView(Button(this).apply {
            setText(R.string.hotspot_back)
            isAllCaps = false
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-2, -2))
        body.addView(label(getString(R.string.history_title), 27, true).apply { setPadding(0, dp(18), 0, dp(6)) })
        body.addView(label(getString(R.string.history_description), 14))
        entries = LinearLayout(this).apply {
            id = R.id.history_entries
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        body.addView(entries)
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        render()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    private fun render() {
        entries.removeAllViews()
        val events = ConnectionHistory.read(prefs)
        if (events.length() == 0) {
            entries.addView(label(getString(R.string.history_empty), 15))
            return
        }
        val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        for (index in 0 until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            val source = if (event.optString("source") == "hotspot") R.string.history_hotspot else R.string.history_phone
            val time = dates.format(Date(event.optLong("time")))
            entries.addView(label(getString(R.string.history_row, getString(source), event.optString("title")), 17, true)
                .apply { setPadding(0, dp(14), 0, 0) })
            entries.addView(label(event.optString("detail"), 15))
            entries.addView(label(time, 13).apply { setTextColor(0xFFB4C4BF.toInt()) })
        }
    }

    private fun label(text: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
