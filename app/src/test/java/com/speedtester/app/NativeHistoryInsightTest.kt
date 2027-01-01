package com.speedtester.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NativeHistoryInsightTest {
    private fun observation(d: Double, u: Double = 20.0, signal: String = "-55 dBm",
        hour: Int = 10, band: String = "5 GHz", server: String = "server", ssid: String = "Home") =
        TestResult("2026-12-20 ${hour.toString().padStart(2, '0')}:00", d, u, 10, 1.0, server,
            networkType = "Wi-Fi", wifiSsid = ssid, wifiSignal = signal, wifiFrequency = band)
    private val expectedNative = System.getenv("SPEEDTESTER_NATIVE_TEST_LIB_DIR") != null

    @Test fun boundedNumericBatchMatchesAllManagedFindings() {
        if (expectedNative) assertNotNull(SpeedInsight.summarizeNative(observation(10.0), emptyList()))
        val rand = Random(128)
        for (attempt in 0 until 700) {
            val latest = observation(rand.nextInt(1, 180).toDouble(), rand.nextInt(1, 50).toDouble(),
                signal = if (attempt % 2 == 0) "-85 dBm" else "-58 dBm",
                hour = attempt % 24, band = if (attempt % 3 == 0) "2.4 GHz" else "5 GHz",
                server = if (attempt % 7 == 0) "other" else "server")
            val older = List(attempt % 35) {
                observation(rand.nextInt(-2, 200).toDouble(), rand.nextInt(-2, 50).toDouble(),
                    signal = listOf("-53 dBm", "-54 dBm", "-55 dBm", "—")[rand.nextInt(4)],
                    hour = rand.nextInt(24), band = listOf("5 GHz", "2.4 GHz", "—")[rand.nextInt(3)],
                    ssid = if (it % 8 == 0) "Other network" else "Home")
            }
            assertEquals("attempt $attempt", SpeedInsight.explain(latest, older, false), SpeedInsight.explain(latest, older))
        }
    }
    @Test fun malformedOrNonfiniteRowsFallBackAndIndexesAreChecked() {
        val latest = observation(20.0)
        val damaged = listOf(observation(Double.NaN), observation(Double.POSITIVE_INFINITY), observation(1e14))
        assertNull(SpeedInsight.summarizeNative(latest, damaged))
        assertEquals(SpeedInsight.explain(latest, damaged, false), SpeedInsight.explain(latest, damaged))
        assertNull(NativeThroughput.decodeHistoryInsight(doubleArrayOf(10.0,1.0,2.0,0.0,99.0,0.0,3.0),3))
        assertNull(NativeThroughput.decodeHistoryInsight(doubleArrayOf(10.0,1.0,2.0,0.0,0.0,0.0,2.0),3))
        assertNull(NativeThroughput.decodeHistoryInsight(doubleArrayOf(Double.NaN,0.0,2.0,0.0,0.0,0.0,2.0),3))
    }

    @Test fun serverChoiceAndDataEstimateMatchManagedReference(){
        val rng=Random(278)
        fun server(i:Int,latency:Long?)=NdtServerCandidate("s$i","Fixture","MU","Mauritius",
            "https://example.invalid/upload","https://example.invalid/upload",latencyMs=latency,serverId="s$i")
        repeat(500){round->
            val servers=List(1+round%8){i->server(i,if((i+round)%5==0)null else rng.nextLong(0,100))}
            val history=List(round%90){i->
                observation(rng.nextInt(-2,250).toDouble(),rng.nextInt(0,80).toDouble(),
                    server="s${rng.nextInt(8)} · Fixture",ssid=if(i%7==0)"Other" else "Home")
            }
            val expected=ServerChoice.automatic(servers,history,"Wi-Fi","Home",false)
            assertEquals(expected,ServerChoice.automatic(servers,history,"Wi-Fi","Home"))
            if(expectedNative)assertNotNull(ServerChoice.nativeIndex(servers,history,"Wi-Fi","Home"))
            for(short in listOf(false,true))
                assertEquals(DataUse.estimateMb(history,"Wi-Fi",short,false),DataUse.estimateMb(history,"Wi-Fi",short))
        }
        if(expectedNative){
            assertEquals(20,NativeThroughput.estimateData(doubleArrayOf(15.0,0.0),true))
            assertEquals(0,NativeThroughput.chooseServer(longArrayOf(-1),DoubleArray(10)))
        }
        assertNull(NativeThroughput.estimateData(doubleArrayOf(1.0,-1.0),true))
        assertNull(NativeThroughput.chooseServer(longArrayOf(1),DoubleArray(10){Double.NaN}))
    }

    @Test fun measureCompleteFindingsWithPackingAndJni() {
        if (!expectedNative) return
        val latest=observation(20.0,5.0,signal="-81 dBm")
        val history=List(20) { observation(100.0+it,20.0+it,signal="-55 dBm",hour=it%24) }
        val managed=SpeedInsight.explain(latest,history,false)
        assertEquals(managed,SpeedInsight.explain(latest,history))
        repeat(1500) { SpeedInsight.explain(latest,history,false); SpeedInsight.explain(latest,history) }
        val bean=java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val id=Thread.currentThread().id
        fun sample(allow:Boolean): Pair<Long,Long> {
            val start=bean?.currentThreadCpuTime ?: System.nanoTime()
            val allocated=bean?.getThreadAllocatedBytes(id) ?: 0L
            repeat(3000) { check(SpeedInsight.explain(latest,history,allow)==managed) }
            return ((bean?.currentThreadCpuTime ?: System.nanoTime())-start)/3000 to
                ((bean?.getThreadAllocatedBytes(id) ?: 0L)-allocated)/3000
        }
        val ref=sample(false); val native=sample(true)
        println("SpeedTester 20-record historical insight host CPU ns/op + JVM bytes/op, reference=$ref native=$native; no device claim")
    }
}
