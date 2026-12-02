package com.vector.messenger.performance

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import java.util.Locale

/** Debug-only, bounded window telemetry. No UI text, media paths, account IDs or screenshots. */
internal class WindowFrameMetrics private constructor(private val window: Window, private val label: String) {
    private val thread = HandlerThread("DefaultFrameMetrics").apply { start() }
    private val handler = Handler(thread.looper)
    private val samples = LongArray(2048)
    private var cursor = 0
    private var count = 0
    private var missed = 0
    private var drops = 0
    private var refresh = 0f
    private val began = SystemClock.elapsedRealtime()
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (total > 0) {
            if (count == 0) {
                refresh = window.decorView.display?.refreshRate ?: 0f
                Log.d("DefaultPerf", "window=$label first_callback_ms=${SystemClock.elapsedRealtime() - began}")
            }
            samples[cursor++ % samples.size] = total
            count++; drops += dropped
            val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0L
            val budget = if (deadline > 0) deadline else if (refresh > 0) (1_000_000_000 / refresh).toLong() else 0L
            if (budget > 0 && total > budget) missed++
        }
    }
    init { window.addOnFrameMetricsAvailableListener(listener, handler) }
    fun report() { handler.post { summary() } }
    private fun summary() {
        if (count == 0) return
        val sorted = samples.copyOf(minOf(count, samples.size)).sortedArray()
        fun percentile(p: Double) = sorted[((sorted.size - 1) * p).toInt()] / 1_000_000.0
        Log.d("DefaultPerf", String.format(Locale.US,
            "window=%s build=debug frames=%d retained=%d p50_ms=%.2f p90_ms=%.2f p95_ms=%.2f missed_budget=%d callback_drops=%d reported_hz=%.2f",
            label, count, sorted.size, percentile(.5), percentile(.9), percentile(.95), missed, drops, refresh))
        cursor = 0; count = 0; missed = 0; drops = 0
    }
    fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        handler.post { summary(); thread.quitSafely() }
    }
    companion object {
        fun attach(window: Window, label: String): WindowFrameMetrics? =
            if (window.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WindowFrameMetrics(window, label) else null
    }
}
