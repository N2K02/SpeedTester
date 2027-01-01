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

    // Already measured bounded probe durations only; Android owns network sockets.
    private external fun qualityNative(values: LongArray): DoubleArray?
    private external fun overallQualityNative(grade: Int, values: LongArray): Int

    internal data class QualityResult(val median: Long?, val jitter: Double?, val successes: Int, val grade: Int?)
    internal data class OverallResult(val grade: Int?)

    internal fun quality(samples: List<Long?>): QualityResult? {
        if (!available || samples.size > MAX_POINTS || samples.any { it != null && it !in 0L..86_400_000L }) return null
        val packed = LongArray(samples.size) { samples[it] ?: -1L }
        val result = try { qualityNative(packed) }
        catch (_: LinkageError) { null } catch (_: SecurityException) { null } ?: return null
        return decodeQuality(result, samples.size)
    }

    internal fun decodeQuality(r: DoubleArray, attempts: Int): QualityResult? {
        if (r.size != 4 || attempts !in 0..MAX_POINTS || !r[2].isFinite() ||
            r[2] != r[2].toInt().toDouble() || r[2].toInt() !in 0..attempts) return null
        val count = r[2].toInt()
        if (count == 0) {
            return if (r[0].isNaN() && r[1].isNaN() && r[3].isNaN())
                QualityResult(null,null,0,null) else null
        }
        if (!r[0].isFinite() || r[0] !in 0.0..86_400_000.0 || r[0] != r[0].toLong().toDouble() ||
            (!r[1].isNaN() && (!r[1].isFinite() || r[1] !in 0.0..86_400_000.0)) ||
            !r[3].isFinite() || r[3] !in 0.0..100.0 || r[3] != r[3].toInt().toDouble()) return null
        return QualityResult(r[0].toLong(),r[1].takeUnless { it.isNaN() },count,r[3].toInt())
    }

    internal fun overallQuality(tcp: QualitySample, endpoints: List<QualityEndpoint>): OverallResult? {
        if (!available || endpoints.size > MAX_POINTS) return null
        val generic = endpoints.filter { it.service == "Internet" || it.service == "Browsing" }
        if (tcp.grade != null && tcp.grade !in 0..100 || generic.any {
                it.attempted !in 0..1000 || it.responses !in 0..1000 ||
                (it.latencyMs != null && it.latencyMs !in 0L..86_400_000L)
            }) return null
        val packed = LongArray(generic.size * 3)
        generic.forEachIndexed { i,e ->
            packed[3*i] = e.attempted.toLong()
            packed[3*i+1] = e.responses.toLong()
            packed[3*i+2] = e.latencyMs ?: -1L
        }
        val result = try { overallQualityNative(tcp.grade ?: -1, packed) }
        catch (_: LinkageError) { -1 } catch (_: SecurityException) { -1 }
        return when (result) {
            -2 -> OverallResult(null)
            in 0..100 -> OverallResult(result)
            else -> null
        }
    }
}
