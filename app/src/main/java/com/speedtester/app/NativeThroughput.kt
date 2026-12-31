package com.speedtester.app

import com.speedtester.app.ThroughputReport.Point
import com.speedtester.app.ThroughputReport.Summary

/** Batch the final measurement and each one-second adaptive ramp decision, never JNI per packet. */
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

    private external fun adaptivePlanNative(target: Int, elapsedMs: Long, previous: Double,
        hasPrevious: Boolean, latest: Double, upload: Boolean, active: Int,
        launched: Int, maxLaunches: Int, plateau: Int): Int

    internal fun adaptivePlan(target: Int, elapsedMs: Long, previous: Double?, latest: Double,
        upload: Boolean, active: Int, launched: Int, maxLaunches: Int, plateau: Int): StreamScaling.Plan? {
        if (!available) return null
        val packed = try {
            adaptivePlanNative(target, elapsedMs, previous ?: 0.0, previous != null, latest,
                upload, active, launched, maxLaunches, plateau)
        } catch (_: LinkageError) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        if (packed < 0 || packed ushr 25 != 0) return null
        val added = packed and 255
        val replacements = (packed ushr 8) and 255
        val nextPlateau = (packed ushr 16) and 255
        if (added !in 0..StreamScaling.STEP || added + target > StreamScaling.MAX ||
            replacements !in 0..(maxLaunches - launched).coerceAtLeast(0) || nextPlateau > 21) return null
        return StreamScaling.Plan(added, replacements, nextPlateau, (packed and (1 shl 24)) != 0, usedRust = true)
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
