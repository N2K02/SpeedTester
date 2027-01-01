package com.speedtester.app

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.random.Random
import java.lang.management.ManagementFactory

class NativeSessionPolicyTest {
    private fun requireNative() {
        val result = NativeThroughput.latencyMetrics(listOf(5L, 8L))
        if (System.getProperty("speedtester.requireNative") == "true") assertNotNull(result)
        else assumeNotNull(result)
    }

    @Test fun batchedLatencyMatchesOldDiscoveryAndIdleValues() {
        requireNative()
        val rng=Random(873)
        for(n in 0..256) {
            val points=List(n){if(rng.nextInt(4)==0)-1L else rng.nextLong(0,86_400_001)}
            val expected=MeasurementReliability.latency(points,false)
            val actual=MeasurementReliability.latency(points)
            assertTrue(actual.usedRust)
            assertEquals(expected,actual.copy(usedRust=false))
        }
        assertNull(NativeThroughput.latencyMetrics(List(257){1L}))
        assertNull(NativeThroughput.latencyMetrics(listOf(Long.MAX_VALUE)))
        assertFalse(MeasurementReliability.latency(listOf(-5L)).usedRust)
    }

    @Test fun gaugeMatchesExistingWindowAndRecoversWhenCapacityReached() {
        requireNative()
        val rng=Random(71)
        var time=-2_000_000_000L
        var bytes=0L
        val reference=GaugeTransferRate(time,750_000_000L,false)
        val fast=GaugeTransferRate(time)
        repeat(10000){i->
            if(i%17!=0)time+=rng.nextLong(100_000_000,500_000_000)
            bytes+=if(i%7==0)0L else rng.nextLong(0,2_000_000)
            assertEquals(reference.sample(time,bytes),fast.sample(time,bytes),0.0001f)
            assertTrue(fast.usedRust)
        }
        val a=GaugeTransferRate(0,750_000_000L,false)
        val b=GaugeTransferRate(0)
        repeat(100){i->assertEquals(a.sample(i.toLong(),i.toLong()),b.sample(i.toLong(),i.toLong()),0.001f)}
        assertFalse(b.usedRust) // overfull ring safely retains all managed samples
        assertEquals(a.sample(800_000_000L,2000L),b.sample(800_000_000L,2000L),0.001f)
    }

    @Test fun uploadPolicyMatchesManagedAndRejectsInvalidOperation() {
        requireNative()
        val rng=Random(551)
        repeat(10000) {
            val size=rng.nextInt(0,4*1024*1024)
            val nanos=rng.nextLong(-2,3_000_000_000L)
            assertEquals(TransferTuning.nextUploadManaged(size,nanos),NativeThroughput.uploadPolicy(0,size,nanos))
            assertEquals(TransferTuning.remainingManaged(size,nanos),NativeThroughput.uploadPolicy(1,size,nanos))
        }
        assertEquals(512*1024,NativeThroughput.uploadPolicy(2,1024*1024,0,512*1024))
        assertNull(NativeThroughput.uploadPolicy(99,100,0))
    }

    @Test fun gaugeBenchmarkIncludesStateAndJni() {
        requireNative()
        val cpu=ManagementFactory.getThreadMXBean()
        val allocations=cpu as? com.sun.management.ThreadMXBean
        fun run(native:Boolean):Triple<Long,Long,Double> {
            val meter=GaugeTransferRate(0,750_000_000L,native)
            val before=cpu.currentThreadCpuTime
            val beforeAlloc=allocations?.currentThreadAllocatedBytes?:-1L
            var sum=0.0
            repeat(50000){i->sum+=meter.sample(i*250_000_000L,i*10_000L)}
            return Triple((cpu.currentThreadCpuTime-before)/50000,
                ((allocations?.currentThreadAllocatedBytes?:-1L)-beforeAlloc)/50000,sum)
        }
        run(false);run(true)
        val managed=run(false);val native=run(true)
        assertEquals(managed.third,native.third,0.01)
        println("GAUGE_HOST_BENCH Kotlin CPU ns/op=${managed.first}, JVM B/op=${managed.second}; Rust JNI CPU ns/op=${native.first}, JVM B/op=${native.second}; no physical battery claim")
    }
}
