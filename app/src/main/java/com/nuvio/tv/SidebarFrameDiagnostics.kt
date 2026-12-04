package com.nuvio.tv

import android.os.SystemClock
import android.util.Log

/**
 * Debug-only aggregated UI frame timings. No extra frame callbacks, polling,
 * disk writes or per-frame log allocation. Phase changes flush the last sample.
 */
internal class SidebarFrameDiagnostics {
    private var start = SystemClock.elapsedRealtime()
    private var phase = "initial"
    private var count = 0
    private var jank = 0
    private var slow50 = 0
    private var slow100 = 0
    private var totalNs = 0L
    private var maxNs = 0L

    @Synchronized fun mark(label: String) {
        if (!BuildConfig.IS_DEBUG_BUILD) return
        val now = SystemClock.elapsedRealtime()
        flushAt(now)
        phase = label
        Log.i("NuvioSidebarPerf", "phase=$label elapsedMs=$now")
    }

    @Synchronized fun frame(durationNs: Long, isJank: Boolean) {
        val now = SystemClock.elapsedRealtime()
        count++
        if (isJank) jank++
        if (durationNs >= 50_000_000L) slow50++
        if (durationNs >= 100_000_000L) slow100++
        totalNs += durationNs
        maxNs = maxOf(maxNs, durationNs)
        if (now - start >= 2_000L) flushAt(now)
    }

    @Synchronized fun flush() {
        if (BuildConfig.IS_DEBUG_BUILD) flushAt(SystemClock.elapsedRealtime())
    }

    private fun flushAt(now: Long) {
        if (count > 0) {
            Log.i("NuvioSidebarPerf", "sample phase=$phase windowMs=${now - start} frames=$count jank=$jank slow50=$slow50 slow100=$slow100 meanUiMs=${totalNs / count / 1_000_000.0} maxUiMs=${maxNs / 1_000_000.0}")
        }
        start = now
        count = 0
        jank = 0
        slow50 = 0
        slow100 = 0
        totalNs = 0L
        maxNs = 0L
    }
}


/** Perfetto section markers on the executing thread; no extra work when not tracing. */
internal inline fun <T> sidebarTrace(name: String, block: () -> T): T {
    if (!BuildConfig.IS_DEBUG_BUILD) return block()
    android.os.Trace.beginSection(name)
    return try { block() } finally { android.os.Trace.endSection() }
}
