package com.speedtester.app

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.random.Random

class NativeWifiSurveyTest {
    private fun point(freq:Int, rssi:Int, width:Int)=WifiAccessPoint("fixture","",freq,rssi,width,"")
    private fun requireNative() {
        val result=NativeThroughput.wifiSurvey(WifiBand.FIVE, emptyList())
        if(System.getProperty("speedtester.requireNative")=="true") assertNotNull(result)
        else assumeNotNull(result)
    }
    @Test fun numericSurveyMatchesKotlinIncludingBandEdgesWidthAndTies() {
        requireNative()
        val rng=Random(321)
        val frequencies=listOf(0,2400,2412,2437,2462,2472,2484,2500,4900,5000,5180,5200,5745,5924,5925,5935,5955,7115,7125,9999)
        val widths=listOf(Int.MIN_VALUE,20,40,80,160,320,Int.MAX_VALUE)
        for(n in (0..100).toList()+listOf(256,1024)){
            val points=List(n){point(frequencies.random(rng),rng.nextInt(-120,0),widths.random(rng))}
            for(band in WifiBand.entries){
                val k=WifiChannelAnalysis.analyzeKotlin(band,points)
                val r=NativeThroughput.wifiSurvey(band,points)!!
                assertEquals(k.best?.channel,r.best?.channel)
                assertEquals(k.ratings.map{it.channel to it.affectedNetworks},r.ratings.map{it.channel to it.affectedNetworks})
                k.ratings.zip(r.ratings).forEach{(a,b)->assertEquals(a.congestion,b.congestion,1e-10)}
                assertTrue(WifiChannelAnalysis.analyze(band,points).usedRust)
            }
        }
    }
    @Test fun referenceSurveyWorksWhenNativeUnavailable() {
        val points=listOf(point(5180,-25,20))
        val k=WifiChannelAnalysis.analyzeKotlin(WifiBand.FIVE,points)
        assertFalse(k.usedRust)
        assertEquals(40,k.best?.channel)
        assertEquals(1,k.ratings.first().affectedNetworks)
        if(NativeThroughput.wifiSurvey(WifiBand.FIVE,points)==null)
            assertEquals(k,WifiChannelAnalysis.analyze(WifiBand.FIVE,points))
    }
    @Test fun rejectsHugeOrMalformedSurveyWithoutLosingFallback() {
        requireNative()
        val points=List(1025){point(5180,-35,20)}
        assertNull(NativeThroughput.wifiSurvey(WifiBand.FIVE,points))
        assertFalse(WifiChannelAnalysis.analyze(WifiBand.FIVE,points).usedRust)
        assertEquals(1025,WifiChannelAnalysis.analyze(WifiBand.FIVE,points).ratings.first().affectedNetworks)
        assertNull(NativeThroughput.wifiSurvey(WifiBand.FIVE,listOf(point(5180,Int.MAX_VALUE,20))))
        assertNull(NativeThroughput.decodeWifiSurvey(WifiBand.TWO_FOUR,1,doubleArrayOf(-1.0,1.0,1.0,0.0,0.0,0.0,0.0)))
        assertNull(NativeThroughput.decodeWifiSurvey(WifiBand.TWO_FOUR,1,doubleArrayOf(5.0,0.0,0.0,0.0,0.0,0.0,0.0)))
    }
    @Test fun compareOneNativeBatchToSameKotlinReport() {
        requireNative()
        val points=List(128){point(5955+20*(it%50),-20-it%80,20 shl (it%4))}
        fun run(native:Boolean):Pair<Long,Double>{
            val start=System.nanoTime()
            var sum=0.0
            repeat(3000){
                val result=if(native)WifiChannelAnalysis.analyze(WifiBand.SIX,points)
                    else WifiChannelAnalysis.analyzeKotlin(WifiBand.SIX,points)
                sum+=result.ratings.sumOf{it.congestion}
            }
            return (System.nanoTime()-start)/3000 to sum
        }
        run(false);run(true)
        val k=run(false);val r=run(true)
        assertEquals(k.second,r.second,1e-7)
        println("WIFI_SURVEY_BENCH 128AP 15channels kotlin ns/call=${k.first} rust JNI ns/call=${r.first}; synthetic host only")
    }
}
