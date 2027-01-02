package com.speedtester.app

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.random.Random

class NativeNetworkQualityTest {
    private fun requireNative() {
        val q=NativeThroughput.quality(listOf(20L,null,21L))
        if (System.getProperty("speedtester.requireNative") == "true") assertNotNull(q)
        else assumeNotNull(q)
    }

    @Test fun bothKernelsMatchKotlinAndDoNotBridgeFailures() {
        requireNative()
        val rng=Random(1932)
        for (size in 0..256) {
            val samples=List(size) { if (rng.nextInt(4)==0) null else rng.nextLong(0,2000) }
            val native=NativeThroughput.quality(samples)!!
            val expected=NetworkQualityLogic.evaluateKotlin(samples)
            assertEquals(expected.latencyMs,native.median)
            assertEquals(expected.successes,native.successes)
            assertEquals(expected.grade,native.grade)
            if (expected.jitterMs==null) assertNull(native.jitter)
            else assertEquals(expected.jitterMs,native.jitter!!,1e-10)
            var used=false
            assertEquals(expected, NetworkQualityLogic.evaluate(samples) { used=it })
            assertTrue(used)
            val endpoints=List(size % 10) { i ->
                val attempts=rng.nextInt(0,10)
                val replies=rng.nextInt(0, attempts+1)
                val type=listOf("Internet","Browsing","Gaming","Streaming")[i%4]
                QualityEndpoint(type,"fixture.invalid",if(replies==0 || i%5==0) null else rng.nextLong(0,1400),
                    if(replies>0) 403 else null, attempts, 0, replies)
            }
            val score=QualityReportLogic.overallKotlin(expected,endpoints)
            assertEquals(score,NativeThroughput.overallQuality(expected,endpoints)!!.grade)
            assertEquals(score,QualityReportLogic.overall(expected,endpoints) { used=it })
            assertTrue(used)
        }
    }

    @Test fun malformedRejectedAndFallbackRetainsLegacy() {
        requireNative()
        assertNull(NativeThroughput.quality(listOf(-1L)))
        assertNull(NativeThroughput.quality(listOf(Long.MAX_VALUE)))
        assertNull(NativeThroughput.quality(List(257){1L}))
        assertNull(NativeThroughput.decodeQuality(doubleArrayOf(0.0,0.0,0.0,1.0),1))
        assertNull(NativeThroughput.decodeQuality(doubleArrayOf(1.0,Double.NaN,2.0,101.0),1))
        val oversized=List(257){20L}
        var used=true
        assertEquals(NetworkQualityLogic.evaluateKotlin(oversized),NetworkQualityLogic.evaluate(oversized){used=it})
        assertFalse(used)
    }

    @Test fun measureRealJniAndKotlinOnBoundedProbeWindows() {
        requireNative()
        val corpus=List(16){i->List(8){j-> if(j%4==0) null else (20+i*j).toLong() }}
        fun run(native:Boolean):Pair<Long,Int> {
            var check=0
            val count=10_000
            val start=System.nanoTime()
            repeat(count) { i ->
                val s=corpus[i%corpus.size]
                check+=(if(native) NetworkQualityLogic.evaluate(s) else NetworkQualityLogic.evaluateKotlin(s)).grade?:0
            }
            return (System.nanoTime()-start)/count to check
        }
        run(false);run(true)
        val k=run(false);val r=run(true)
        assertEquals(k.second,r.second)
        println("QUALITY_HOST_BENCH 8 probes kotlin ns/call=${k.first}, rust JNI ns/call=${r.first}; no physical claim")
    }
}
