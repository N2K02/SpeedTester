package com.speedtester.app

import com.speedtester.app.ThroughputReport.Point
import com.speedtester.app.ThroughputReport.Summary

/** Batch the final measurement only, never make JNI calls for individual packets or live samples. */
internal object NativeThroughput {
    private const val MAX_POINTS = 256
    private val available by lazy {
        try {
            System.loadLibrary("speedtester_throughput")
            true
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private external fun summarizeNative(points: LongArray): DoubleArray?

    fun summarize(points: List<Point>): Summary? {
        if (points.size > MAX_POINTS || !available) return null
        val packed = LongArray(points.size * 2)
        points.forEachIndexed { i, point ->
            packed[2 * i] = point.nanos
            packed[2 * i + 1] = point.bytes
        }
        val result = try {
            summarizeNative(packed)
        } catch (_: LinkageError) {
            null
        } catch (_: SecurityException) {
            null
        } ?: return null
        return decode(result)
    }

    internal fun decode(result: DoubleArray): Summary? {
        if (result.size != 3 || (result[0] != 0.0 && result[0] != 1.0) ||
            !result[1].isFinite() || result[1] < 0.0) return null
        val trimmed = result[2].takeUnless { it.isNaN() }
        if (trimmed != null && (!trimmed.isFinite() || trimmed < 0.0 || trimmed > result[1] * (1.0 + 1e-12))) return null
        return Summary(result[0] == 1.0, result[1], trimmed, usedRust = true)
    }
}
