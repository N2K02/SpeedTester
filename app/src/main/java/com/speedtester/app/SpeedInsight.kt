package com.speedtester.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Learns what is normal on each network from the tests saved on this phone, and says in plain words
 * how a new result compares and why. Nothing is sent anywhere, and a result is never changed.
 */
internal object SpeedInsight {
    enum class Tone { GOOD, NEUTRAL, ATTENTION }
    data class Finding(val text: String, val tone: Tone)
    data class Usual(val middle: Double, val spread: Double)

    /** Fewer earlier tests than this say nothing about what is normal. */
    const val MIN_TESTS = 3
    private const val REMEMBERED = 20
    private val reportedRust = java.util.concurrent.atomic.AtomicBoolean(false)
    private val reportedHistoryRust = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun known(value: String) = value.isNotBlank() && value != "Unavailable" && value != "—"

    fun networkName(result: TestResult): String = when {
        result.networkType != "Wi-Fi" -> result.networkType.lowercase()
        known(result.wifiSsid) -> "\"${result.wifiSsid}\""
        else -> "Wi-Fi"
    }

    fun sameNetwork(a: TestResult, b: TestResult): Boolean =
        a.networkType == b.networkType && (a.networkType != "Wi-Fi" || a.wifiSsid == b.wifiSsid)

    /** Median and spread, so one odd test doesn't move what counts as normal. */
    fun usual(values: List<Double>): Usual? {
        val valid = values.filter { it.isFinite() && it > 0.0 }
        if (valid.size < MIN_TESTS) return null
        val middle = median(valid)
        return Usual(middle, 1.4826 * median(valid.map { abs(it - middle) }))
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val half = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[half] else (sorted[half - 1] + sorted[half]) / 2
    }

    /** Networks that always vary a lot need a bigger difference before it means something. */
    private fun unusual(value: Double, usual: Usual): Boolean =
        abs(value - usual.middle) > max(usual.middle * 0.25, usual.spread * 3)

    fun signalDbm(text: String): Int? = text.substringBefore(" dBm").trim().toIntOrNull()?.takeIf { it in -126..-1 }

    private fun slowBand(text: String) = text.startsWith("2.4")

    /** [older] is the saved history without [latest], newest first. */
    fun explain(latest: TestResult, older: List<TestResult>, allowNative: Boolean = true): List<Finding> {
        val earlier = older.asSequence().filter { sameNetwork(it, latest) }.take(REMEMBERED).toList()
        val summary = if (allowNative) summarizeNative(latest, earlier) else null
        if (summary != null) {
            // Privacy-safe backend markers; no counts, identifiers or saved values.
            val first = reportedRust.compareAndSet(false, true)
            val nonempty = earlier.isNotEmpty() && reportedHistoryRust.compareAndSet(false, true)
            try {
                if (first) android.util.Log.d("SpeedTester-INSIGHT", "history insight engine: rust")
                if (nonempty) android.util.Log.d("SpeedTester-INSIGHT", "history insight nonempty batch: rust")
            } catch (_: RuntimeException) { /* Host test stub */ }
        }
        val findings = mutableListOf<Finding>()
        val download = if (summary != null) summary.download else usual(earlier.map { it.download })
        val upload = if (summary != null) summary.upload else usual(earlier.map { it.upload })
        val slowDownload = download != null && latest.download < download.middle && unusual(latest.download, download)
        val slowUpload = upload != null && latest.upload < upload.middle && unusual(latest.upload, upload)
        val network = networkName(latest)
        when {
            download == null -> findings += Finding(
                "After ${MIN_TESTS - (summary?.positiveDownloads ?: earlier.count { it.download > 0 })} more tests on $network, SpeedTester can tell you what is normal here.",
                Tone.NEUTRAL)
            slowDownload -> findings += Finding(
                "Download is ${below(latest.download, download)}% below your usual ${mbps(download.middle)} on $network.", Tone.ATTENTION)
            unusual(latest.download, download) -> findings += Finding(
                "Download is faster than your usual ${mbps(download.middle)} on $network.", Tone.GOOD)
            else -> findings += Finding("Download is normal for $network, where you usually get ${mbps(download.middle)}.", Tone.GOOD)
        }
        if (slowUpload) findings += Finding(
            "Upload is ${below(latest.upload, upload)}% below your usual ${mbps(upload.middle)}.", Tone.ATTENTION)
        if (slowDownload || slowUpload) findings += Finding(if (summary != null) nativeCause(latest, summary) else cause(latest, earlier), Tone.NEUTRAL)
        delayUnderLoad(latest)?.let(findings::add)
        if (latest.probeCount >= 10 && latest.failedProbes * 5 >= latest.probeCount) findings += Finding(
            "${latest.failedProbes} of ${latest.probeCount} connection checks failed, so calls may break up.", Tone.ATTENTION)
        return findings
    }

    internal fun summarizeNative(latest: TestResult, earlier: List<TestResult>): NativeThroughput.HistoryInsight? {
        if (earlier.size > REMEMBERED) return null
        val rows = DoubleArray(earlier.size * 6)
        earlier.forEachIndexed { i, test ->
            rows[i*6] = test.download
            rows[i*6+1] = test.upload
            rows[i*6+2] = (signalDbm(test.wifiSignal) ?: 0).toDouble()
            rows[i*6+3] = (hourOf(test.date) ?: -1).toDouble()
            rows[i*6+4] = if (!known(test.wifiFrequency)) 0.0 else if (slowBand(test.wifiFrequency)) 2.0 else 1.0
            rows[i*6+5] = if (test.server == latest.server) 1.0 else 0.0
        }
        return NativeThroughput.historyInsight(rows, signalDbm(latest.wifiSignal) ?: 0,
            hourOf(latest.date) ?: -1, slowBand(latest.wifiFrequency))
    }

    private fun nativeCause(latest: TestResult, summary: NativeThroughput.HistoryInsight): String = when (summary.cause) {
        1 -> "Likely cause: a weaker Wi-Fi signal, ${signalDbm(latest.wifiSignal)} dBm instead of the usual ${summary.usualSignal}. Move closer to the router."
        2 -> "Likely cause: the phone was on the slower 2.4 GHz band. You are usually on 5 GHz here."
        3 -> "This was the first test with this server, so the server itself may be slower."
        4 -> "This network is often slower around ${"%02d:00".format(java.util.Locale.ROOT, hourOf(latest.date))}, probably because many people use it then."
        else -> "The signal, band and server look the same as usual, so the router or the provider is the likely cause."
    }

    private fun below(value: Double, usual: Usual) = ((1 - value / usual.middle) * 100).roundToInt().coerceIn(1, 100)

    private fun mbps(value: Double) = if (value >= 10) "${value.roundToInt()} Mbps" else "%.1f Mbps".format(java.util.Locale.ROOT, value)

    /** The first difference that explains a slow result, from most to least likely. */
    private fun cause(latest: TestResult, earlier: List<TestResult>): String {
        val signal = signalDbm(latest.wifiSignal)
        val usualSignal = earlier.mapNotNull { signalDbm(it.wifiSignal) }.takeIf { it.size >= MIN_TESTS }
            ?.let { median(it.map(Int::toDouble)).roundToInt() }
        if (signal != null && usualSignal != null && signal <= -67 && usualSignal - signal >= 8)
            return "Likely cause: a weaker Wi-Fi signal, $signal dBm instead of the usual $usualSignal. Move closer to the router."
        val bands = earlier.map { it.wifiFrequency }.filter(::known)
        if (slowBand(latest.wifiFrequency) && bands.size >= MIN_TESTS && bands.count(::slowBand) * 2 < bands.size)
            return "Likely cause: the phone was on the slower 2.4 GHz band. You are usually on 5 GHz here."
        val server = latest.server
        if (earlier.size >= MIN_TESTS && earlier.none { it.server == server })
            return "This was the first test with this server, so the server itself may be slower."
        val hour = hourOf(latest.date)
        if (hour != null) {
            val near = earlier.filter { t -> hourOf(t.date)?.let { apart(it, hour) <= 2 } == true }.map { it.download }
            val far = earlier.filter { t -> hourOf(t.date)?.let { apart(it, hour) > 2 } == true }.map { it.download }
            val nearUsual = usual(near); val farUsual = usual(far)
            if (nearUsual != null && farUsual != null && nearUsual.middle < farUsual.middle * 0.75)
                return "This network is often slower around ${"%02d:00".format(java.util.Locale.ROOT, hour)}, probably because many people use it then."
        }
        return "The signal, band and server look the same as usual, so the router or the provider is the likely cause."
    }

    /** Test dates are saved as "yyyy-MM-dd HH:mm". */
    fun hourOf(date: String): Int? = date.substringAfter(' ', "").substringBefore(':').toIntOrNull()?.takeIf { it in 0..23 }

    private fun apart(a: Int, b: Int): Int = abs(a - b).let { minOf(it, 24 - it) }

    /** A connection can be fast and still feel slow, when replies wait behind a big download. */
    fun delayUnderLoad(result: TestResult): Finding? {
        if (result.ping < 0 || result.loadedPing < 0) return null
        val added = result.loadedPing - result.ping
        return when {
            added >= 150 -> Finding("Replies take ${result.loadedPing} ms instead of ${result.ping} ms while the line is busy. " +
                "Calls and games will stutter during big downloads.", Tone.ATTENTION)
            added >= 60 -> Finding("Replies slow down from ${result.ping} to ${result.loadedPing} ms while the line is busy. " +
                "You may notice it in games.", Tone.NEUTRAL)
            else -> null
        }
    }
}

/** Picks the test server by itself, from what earlier tests on this network showed. */
internal object ServerChoice {
    private const val MIN_TESTS = 2

    /** Saved results name the server as "host · city". */
    private fun hostOf(result: TestResult) = result.server.substringBefore(" · ")

    /**
     * The server that gave the best downloads on this network, as long as it answers now.
     * Without enough earlier tests, the one that answers quickest: the slowest part of a test should
     * be the connection and not the server.
     */
    fun automatic(servers: List<NdtServerCandidate>, history: List<TestResult>, networkType: String, ssid: String,
                  allowNative:Boolean=true): NdtServerCandidate? {
        if(allowNative) nativeIndex(servers,history,networkType,ssid)?.let{return servers[it]}
        return automaticManaged(servers,history,networkType,ssid)
    }
    internal fun nativeIndex(servers:List<NdtServerCandidate>,history:List<TestResult>,networkType:String,ssid:String):Int?{
        if(servers.size !in 1..256)return null
        if(servers.any{(it.latencyMs?:0L)<0})return null
        val latencies=LongArray(servers.size){servers[it].latencyMs?:-1L}
        val data=DoubleArray(servers.size*10)
        val groups=HashMap<String,MutableList<Double>>()
        for(s in servers)if(s.latencyMs!=null)groups.getOrPut(s.host){ArrayList(10)}
        for(t in history){
            if(t.networkType!=networkType||(networkType=="Wi-Fi"&&t.wifiSsid!=ssid)||!(t.download>0.0))continue
            val group=groups[hostOf(t)]?:continue
            if(group.size<10)group.add(t.download)
        }
        for((i,s) in servers.withIndex())if(s.latencyMs!=null)
            groups[s.host]?.forEachIndexed{j,v->data[i*10+j]=v}
        return NativeThroughput.chooseServer(latencies,data)
    }
    private fun automaticManaged(servers: List<NdtServerCandidate>, history: List<TestResult>, networkType: String, ssid: String): NdtServerCandidate? {
        val answering = servers.filter { it.latencyMs != null }
        val here = history.filter { it.networkType == networkType && (networkType != "Wi-Fi" || it.wifiSsid == ssid) }
        val proven = answering.mapNotNull { server ->
            val downloads = here.filter { hostOf(it) == server.host }.map { it.download }.filter { it > 0 }.take(10).sorted()
            if (downloads.size < MIN_TESTS) null else server to downloads[downloads.size / 2]
        }
        return proven.maxByOrNull { it.second }?.first
            ?: answering.minByOrNull { it.latencyMs ?: Long.MAX_VALUE } ?: servers.firstOrNull()
    }
}

/** How much a test costs on a metered connection. */
internal object DataUse {
    /** Seconds of transfer per direction, for the estimate only. */
    private const val FULL_SECONDS = 12.0
    private const val SHORT_SECONDS = 8.0

    fun estimateMb(history: List<TestResult>, networkType: String, short: Boolean, allowNative:Boolean=true): Int? {
        val here = history.asSequence().filter { it.networkType == networkType && it.download > 0 }.take(10).toList()
        if (here.isEmpty()) return null
        if(allowNative){
            val rows=DoubleArray(here.size*2)
            here.forEachIndexed{i,t->rows[i*2]=t.download;rows[i*2+1]=t.upload}
            NativeThroughput.estimateData(rows,short)?.let{return it}
        }
        val seconds = if (short) SHORT_SECONDS else FULL_SECONDS
        val each = here.map { (it.download + it.upload) * seconds / 8 }.sorted()
        return (each[each.size / 2] / 10).roundToInt().coerceAtLeast(1) * 10
    }

    fun text(bytes: Long): String = when {
        bytes <= 0 -> "—"
        bytes >= 1_000_000_000 -> "%.2f GB".format(java.util.Locale.ROOT, bytes / 1e9)
        else -> "%.0f MB".format(java.util.Locale.ROOT, bytes / 1e6)
    }
}

/**
 * Length of one direction. The short form is for metered connections: it stops as soon as the speed
 * holds steady, which keeps the same way of measuring and uses about a third less data.
 */
internal data class PhaseLength(val minimumSeconds: Long, val maximumSeconds: Long, val minimumMeasureMs: Long) {
    companion object {
        val FULL = PhaseLength(12L, 18L, 6_000L)
        val SHORT = PhaseLength(7L, 12L, 4_500L)
    }
}
