package com.speedtester.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedInsightTest {
    private fun test(
        down: Double, up: Double = 20.0, date: String = "2026-12-20 10:00", signal: String = "-55 dBm",
        band: String = "5 GHz (5180 MHz)", server: String = "a.example:8080 · Port Louis", ssid: String = "Home",
        type: String = "Wi-Fi", ping: Long = 10, loaded: Long = 25, failed: Int = 0,
    ) = TestResult(date, down, up, ping, 1.0, server, loadedPing = loaded, failedProbes = failed, probeCount = 40,
        networkType = type, wifiSignal = signal, wifiFrequency = band, wifiSsid = ssid)

    private val usual = listOf(98.0, 102.0, 100.0, 97.0, 104.0).map { test(it) }
    private fun words(latest: TestResult, older: List<TestResult> = usual) = SpeedInsight.explain(latest, older).joinToString(" ") { it.text }

    @Test fun itSaysNothingAboutNormalBeforeItKnows() {
        assertTrue(words(test(10.0), usual.take(1)).contains("After 2 more tests"))
        assertTrue(words(test(10.0), emptyList()).contains("After 3 more tests"))
    }

    @Test fun aNormalResultIsCalledNormal() {
        val findings = SpeedInsight.explain(test(95.0), usual)
        assertEquals(1, findings.size)
        assertEquals(SpeedInsight.Tone.GOOD, findings.single().tone)
        assertTrue(findings.single().text.contains("100 Mbps"))
    }

    @Test fun aSlowResultGetsTheMostLikelyCause() {
        assertTrue(words(test(45.0)).contains("55% below your usual 100 Mbps"))
        assertTrue(words(test(45.0, signal = "-80 dBm")).contains("weaker Wi-Fi signal, -80 dBm instead of the usual -55"))
        assertTrue(words(test(45.0, band = "2.4 GHz (2412 MHz)")).contains("2.4 GHz"))
        assertTrue(words(test(45.0, server = "b.example:8080 · Floreal")).contains("first test with this server"))
        assertTrue(words(test(45.0)).contains("router or the provider"))
    }

    @Test fun busyHoursAreLearned() {
        val evenings = listOf(48.0, 52.0, 50.0).map { test(it, date = "2026-12-20 20:15") }
        val mornings = List(6) { test(100.0) }
        assertTrue(words(test(40.0, date = "2026-12-21 21:00"), evenings + mornings).contains("often slower around 21:00"))
    }

    @Test fun networksAreNeverMixed() {
        val mobile = List(5) { test(30.0, type = "Mobile data", ssid = "Unavailable") }
        assertTrue(words(test(31.0, type = "Mobile data", ssid = "Unavailable"), usual + mobile).contains("normal for mobile data"))
        assertTrue(words(test(30.0, ssid = "Cafe")).contains("After 3 more tests on \"Cafe\""))
    }

    @Test fun oneOddTestDoesNotChangeWhatIsNormalAndUnsteadyNetworksGetMoreRoom() {
        assertEquals(100.0, SpeedInsight.usual(listOf(98.0, 100.0, 102.0, 900.0, 99.0))!!.middle, 0.01)
        val unsteady = listOf(40.0, 160.0, 100.0, 60.0, 140.0).map { test(it) }
        assertTrue(words(test(55.0), unsteady).contains("normal"))
        assertNull(SpeedInsight.usual(listOf(0.0, Double.NaN, 5.0, 6.0)))
    }

    @Test fun aBusyLineThatAnswersSlowlyIsPointedOut() {
        assertNull(SpeedInsight.delayUnderLoad(test(100.0)))
        assertNull(SpeedInsight.delayUnderLoad(test(100.0, loaded = -1)))
        assertEquals(SpeedInsight.Tone.NEUTRAL, SpeedInsight.delayUnderLoad(test(100.0, loaded = 90))!!.tone)
        assertEquals(SpeedInsight.Tone.ATTENTION, SpeedInsight.delayUnderLoad(test(100.0, loaded = 400))!!.tone)
        assertTrue(words(test(100.0, failed = 12)).contains("12 of 40 connection checks failed"))
    }

    @Test fun savedTextIsReadSafely() {
        assertEquals(-61, SpeedInsight.signalDbm("-61 dBm"))
        assertNull(SpeedInsight.signalDbm("—"))
        assertEquals(9, SpeedInsight.hourOf("2026-12-20 09:05"))
        assertNull(SpeedInsight.hourOf("yesterday"))
    }

    private fun server(host: String, latency: Long?) = NdtServerCandidate(host, "Port Louis", "MU", "Mauritius",
        "https://$host/upload.php", "https://$host/upload.php", latencyMs = latency, serverId = host)

    @Test fun theServerWithTheBestResultsHereIsChosen() {
        val servers = listOf(server("quick", 3), server("fast", 9), server("gone", null))
        fun at(host: String, down: Double, ssid: String = "Home") = test(down, server = "$host · Port Louis", ssid = ssid)
        val history = listOf(at("quick", 60.0), at("quick", 62.0), at("fast", 110.0), at("fast", 108.0), at("gone", 500.0), at("gone", 500.0))
        assertEquals("fast", ServerChoice.automatic(servers, history, "Wi-Fi", "Home")!!.host)
        assertEquals("nothing known on this network", "quick", ServerChoice.automatic(servers, history, "Wi-Fi", "Cafe")!!.host)
        assertEquals("one lucky test is not enough", "quick", ServerChoice.automatic(servers, listOf(at("fast", 900.0)), "Wi-Fi", "Home")!!.host)
        assertEquals("gone", ServerChoice.automatic(listOf(server("gone", null)), history, "Wi-Fi", "Home")!!.host)
        assertNull(ServerChoice.automatic(emptyList(), history, "Wi-Fi", "Home"))
    }

    @Test fun dataUseIsEstimatedFromEarlierTests() {
        val mobile = List(3) { test(60.0, up = 20.0, type = "Mobile data") }
        assertEquals(120, DataUse.estimateMb(mobile, "Mobile data", short = false))
        assertEquals(80, DataUse.estimateMb(mobile, "Mobile data", short = true))
        assertNull(DataUse.estimateMb(mobile, "Wi-Fi", short = true))
        assertEquals("250 MB", DataUse.text(250_400_000))
        assertEquals("1.20 GB", DataUse.text(1_200_000_000))
        assertEquals("—", DataUse.text(0))
    }

    @Test fun theShortTestStillLeavesRoomToMeasure() {
        for (length in listOf(PhaseLength.FULL, PhaseLength.SHORT)) {
            assertTrue(length.minimumMeasureMs >= 4_000L) // Four separate seconds decide whether the speed is steady.
            assertTrue(length.minimumSeconds * 1_000 > length.minimumMeasureMs)
            assertTrue(length.maximumSeconds > length.minimumSeconds)
        }
        assertTrue(PhaseLength.SHORT.maximumSeconds <= PhaseLength.FULL.minimumSeconds)
    }

    @Test fun dataUsedSurvivesSavingAndOldHistoryStillOpens() {
        val saved = test(50.0).copy(dataUsedBytes = 123_456_789)
        assertEquals(saved, HistoryJsonCodec.decode(HistoryJsonCodec.encode(listOf(saved)).toString()).single())
        assertEquals(0L, HistoryJsonCodec.decode("""[{"date":"x","download":1}]""").single().dataUsedBytes)
        assertTrue(SpeedHistoryCsv.export(listOf(saved)).contains("123456789"))
    }

    @Test fun theRouterPermissionOnlyExistsFromAndroid17() {
        assertFalse(LocalNetworkAccess.exists(36))
        assertTrue(LocalNetworkAccess.exists(37))
    }
}
