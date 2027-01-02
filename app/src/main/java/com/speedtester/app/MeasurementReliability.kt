package com.speedtester.app

/** Fail closed when all throughput workers have exhausted retries before the test deadline. */
internal object MeasurementReliability {
    fun allWorkersFailed(completedWorkers: Int, totalWorkers: Int, phaseStopped: Boolean): Boolean =
        totalWorkers > 0 && completedWorkers >= totalWorkers && !phaseStopped

    /** Recover dead workers during ramp-up only, with a strict lifetime launch budget. */
    fun replacementCount(active: Int, target: Int, launched: Int, maxLaunches: Int): Int =
        (target - active).coerceAtLeast(0).coerceAtMost((maxLaunches - launched).coerceAtLeast(0))

    data class Latency(val discoveryMedian: Long?, val mean: Long, val jitter: Double, val usedRust: Boolean)

    /** One batch for both mean and jitter; no repeated list filtering or Pair allocations. */
    fun latency(probes: List<Long>, allowNative: Boolean = true): Latency =
        (if (allowNative) NativeThroughput.latencyMetrics(probes) else null) ?: latencyManaged(probes)

    internal fun latencyManaged(probes: List<Long>): Latency {
        val valid = probes.filter { it >= 0 }
        val sorted = valid.sorted()
        val mid = sorted.size / 2
        val median = when {
            sorted.size < 2 -> null
            sorted.size % 2 == 1 -> sorted[mid]
            else -> sorted[mid-1] + (sorted[mid] - sorted[mid-1]) / 2
        }
        return Latency(median, if (valid.isEmpty()) -1L else valid.average().toLong(),
            if (valid.size < 2) 0.0 else valid.zipWithNext { a,b -> kotlin.math.abs(a-b).toDouble() }.average(), false)
    }

    /** A single lucky connection is not sufficient evidence for server ranking. */
    fun discoveryPingMs(probes: List<Long>): Long? = latency(probes).discoveryMedian
    fun idlePingMs(successfulProbes: List<Long>): Long = latency(successfulProbes).mean
    fun idleJitterMs(successfulProbes: List<Long>): Double = latency(successfulProbes).jitter
}
