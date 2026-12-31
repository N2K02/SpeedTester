package com.speedtester.app

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.random.Random
import java.lang.management.ManagementFactory

class NativeThroughputTest {
    private fun points(size: Int, seed: Int): List<ThroughputReport.Point> {
        val rng = Random(seed)
        var nanos = -2_000_000_000L
        var bytes = 0L
        return List(size) {
            nanos += rng.nextLong(1L, 400_000_000L)
            // Include stalls and acknowledgements delivered in large batches.
            bytes += if (it % 3 == 0) 0L else rng.nextLong(0L, 20_000_000L)
            ThroughputReport.Point(nanos, bytes)
        }
    }

    private fun requireNative(): Unit {
        val summary = NativeThroughput.summarize(points(32, 1))
        if (System.getProperty("speedtester.requireNative") == "true") {
            assertNotNull("CI must load and run the real host JNI library", summary)
        } else assumeNotNull(summary)
    }

    private fun equivalent(a: ThroughputReport.Summary, b: ThroughputReport.Summary) {
        assertEquals(a.stable, b.stable)
        assertEquals(a.sustainedPeak, b.sustainedPeak, 0.0)
        if (a.trimmedMbps == null) assertNull(b.trimmedMbps)
        else assertEquals(a.trimmedMbps, b.trimmedMbps!!, 1e-9 * a.trimmedMbps.coerceAtLeast(1.0))
    }

    @Test fun syntheticWindowsMatchKotlinThroughRealJni() {
        requireNative()
        for (size in 0..256) {
            val points = points(size, 231 + size)
            val native = NativeThroughput.summarize(points)!!
            assertTrue(native.usedRust)
            equivalent(ThroughputReport.summarizeKotlin(points), native)
            equivalent(ThroughputReport.summarizeKotlin(points), ThroughputReport.summarize(points))
        }
    }

    @Test fun fallbackPreservesExistingResultsOnUnavailableOrRejectedInput() {
        val traces = listOf(
            points(0, 1), points(27, 9), points(257, 5),
            listOf(ThroughputReport.Point(1, 2), ThroughputReport.Point(1, 3)),
            listOf(ThroughputReport.Point(1, 2), ThroughputReport.Point(1_000_000_001, 1))
        )
        for (p in traces) {
            val fallback = ThroughputReport.summarize(p) { null }
            assertFalse(fallback.usedRust)
            equivalent(ThroughputReport.summarizeKotlin(p), fallback)
        }
    }

    @Test fun invalidInputRejectedWithNativeLibraryPresent() {
        requireNative()
        for (p in listOf(
            points(257, 1),
            listOf(ThroughputReport.Point(1, 2), ThroughputReport.Point(1, 3)),
            listOf(ThroughputReport.Point(1, 2), ThroughputReport.Point(2, 1)),
            listOf(ThroughputReport.Point(Long.MIN_VALUE, 0), ThroughputReport.Point(Long.MAX_VALUE, 1))
        )) {
            assertNull(NativeThroughput.summarize(p))
            assertFalse(ThroughputReport.summarize(p).usedRust)
        }
    }

    @Test fun rejectsInvalidNativeResultWithoutChangingHeadline() {
        for (r in listOf(doubleArrayOf(), doubleArrayOf(0.0, -1.0, Double.NaN),
            doubleArrayOf(2.0, 3.0, 2.0), doubleArrayOf(1.0, 3.0, 4.0),
            doubleArrayOf(1.0, Double.POSITIVE_INFINITY, 2.0))) {
            assertNull(NativeThroughput.decode(r))
        }
        assertNull(NativeThroughput.decode(doubleArrayOf(0.0, 1.0, Double.NaN))!!.trimmedMbps)
    }

    @Test fun measureIdenticalSamplesWithJniAndPackingIncluded() {
        requireNative()
        // Indicative JVM host microbenchmark; no speed/battery claim or flaky threshold.
        // Compare both single-pass summaries, including Kotlin packing and JNI result decode.
        val count = 2_000
        val cpuBean = ManagementFactory.getThreadMXBean()
        val allocationBean = cpuBean as? com.sun.management.ThreadMXBean
        fun cpuNow(): Long? = runCatching {
            if (cpuBean.isCurrentThreadCpuTimeSupported && cpuBean.isThreadCpuTimeEnabled)
                cpuBean.currentThreadCpuTime.takeIf { it >= 0 } else null
        }.getOrNull()
        fun allocatedNow(): Long? = runCatching {
            if (allocationBean?.isThreadAllocatedMemorySupported == true && allocationBean.isThreadAllocatedMemoryEnabled)
                allocationBean.currentThreadAllocatedBytes.takeIf { it >= 0 } else null
        }.getOrNull()
        data class Sample(val elapsed: Long, val cpu: Long?, val allocated: Long?, val checksum: Double)
        fun delta(start: Long?, end: Long?): Long? =
            if (start != null && end != null && end >= start) end - start else null
        for (size in listOf(17, 33, 65, 256)) {
            val trace = List(8) { points(size, size + it) }
            fun run(native: Boolean, iterations: Int): Sample {
                var checksum = 0.0
                val allocatedStart = allocatedNow()
                val cpuStart = cpuNow()
                val start = System.nanoTime()
                repeat(iterations) { i ->
                    val p = trace[i % trace.size]
                    val result = if (native) NativeThroughput.summarize(p)!! else ThroughputReport.summarizeKotlin(p)
                    checksum += result.sustainedPeak + (result.trimmedMbps ?: 0.0) + if (result.stable) 1.0 else 0.0
                }
                val elapsed = System.nanoTime() - start
                return Sample(elapsed, delta(cpuStart, cpuNow()), delta(allocatedStart, allocatedNow()), checksum)
            }
            run(false, 1_500)
            run(true, 1_500)
            val kotlinTimes = mutableListOf<Sample>()
            val rustTimes = mutableListOf<Sample>()
            repeat(5) { round ->
                val (k, r) = if (round % 2 == 0) {
                    val a = run(false, count)
                    val b = run(true, count)
                    a to b
                } else {
                    val b = run(true, count)
                    val a = run(false, count)
                    a to b
                }
                assertEquals(k.checksum, r.checksum, 1e-9 * k.checksum.coerceAtLeast(1.0))
                kotlinTimes += k
                rustTimes += r
            }
            fun medianPerCall(samples: List<Sample>, metric: (Sample) -> Long?): String =
                samples.mapNotNull(metric).takeIf { it.size == samples.size }
                    ?.sorted()?.let { (it[it.size / 2] / count).toString() } ?: "unavailable"
            println("THROUGHPUT_BENCH points=$size kotlin_ns=${medianPerCall(kotlinTimes) { it.elapsed }} " +
                "rust_jni_ns=${medianPerCall(rustTimes) { it.elapsed }} " +
                "kotlin_cpu_ns=${medianPerCall(kotlinTimes) { it.cpu }} rust_jni_cpu_ns=${medianPerCall(rustTimes) { it.cpu }} " +
                "kotlin_jvm_alloc_bytes=${medianPerCall(kotlinTimes) { it.allocated }} " +
                "rust_jni_jvm_alloc_bytes=${medianPerCall(rustTimes) { it.allocated }} runs=5 iterations=$count")
        }
    }
}
