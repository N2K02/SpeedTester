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

    private external fun wifiOrderNative(band:Int,numericPoints:IntArray):IntArray?

    internal fun wifiOrder(band:WifiBand,points:List<WifiAccessPoint>):List<WifiAccessPoint>? {
        if(!available||points.size>1024)return null
        val rows=IntArray(points.size*2)
        points.forEachIndexed{i,p->rows[i*2]=p.frequencyMhz;rows[i*2+1]=p.rssiDbm}
        val result=try{wifiOrderNative(band.ordinal,rows)}
            catch(_:LinkageError){null} catch(_:SecurityException){null}?:return null
        return decodeWifiOrder(band,points,result)
    }

    internal fun decodeWifiOrder(band:WifiBand,points:List<WifiAccessPoint>,result:IntArray):List<WifiAccessPoint>? {
        if(result.size>points.size)return null
        val seen=BooleanArray(points.size)
        var previous=-1
        for(i in result){
            if(i !in points.indices||seen[i])return null
            val point=points[i]
            if(point.band!=band||point.channel<=0)return null
            if(previous>=0&&(points[previous].rssiDbm<point.rssiDbm||
                points[previous].rssiDbm==point.rssiDbm&&previous>=i))return null
            seen[i]=true;previous=i
        }
        if(points.indices.any{!seen[it]&&points[it].band==band&&points[it].channel>0})return null
        return result.map{points[it]}
    }

    private external fun wifiSurveyNative(band: Int, numericPoints: IntArray): DoubleArray?

    internal fun wifiSurvey(band: WifiBand, points: List<WifiAccessPoint>): WifiChannelAnalysis.Survey? {
        if (!available || points.size > 1024) return null
        val packed = IntArray(points.size * 3)
        points.forEachIndexed { i,p ->
            packed[i*3] = p.frequencyMhz
            packed[i*3+1] = p.rssiDbm
            packed[i*3+2] = p.widthMhz
        }
        val native = try { wifiSurveyNative(band.ordinal, packed) }
            catch (_: LinkageError) { null } catch (_: SecurityException) { null } ?: return null
        return decodeWifiSurvey(band,points.size,native)
    }

    internal fun decodeWifiSurvey(band: WifiBand, count: Int, raw: DoubleArray): WifiChannelAnalysis.Survey? {
        val channels = WifiChannelAnalysis.candidatesFor(band)
        if (count !in 0..1024 || raw.size != 1 + 2*channels.size ||
            !raw[0].isFinite() || raw[0] != raw[0].toInt().toDouble() ||
            raw[0].toInt() !in -1 until channels.size) return null
        for (i in channels.indices) {
            val congestion=raw[1+2*i]
            val affected=raw[2+2*i]
            if (!congestion.isFinite() || congestion < 0.0 || !affected.isFinite() ||
                affected != affected.toInt().toDouble() || affected.toInt() !in 0..count ||
                congestion > affected * (1.0 + 1e-12)) return null
        }
        val ratings=channels.mapIndexed { i,ch -> WifiChannelRating(ch,raw[1+i*2],raw[2+i*2].toInt()) }
        val best = raw[0].toInt().takeIf { it >= 0 }?.let(ratings::get)
        // Check that the chosen candidate is the lowest score with the same tie-break.
        if (best != null && ratings.any { it.congestion < best.congestion ||
                    (it.congestion == best.congestion && it.channel < best.channel) }) return null
        if (best == null && ratings.any { it.affectedNetworks != 0 }) return null
        return WifiChannelAnalysis.Survey(ratings,best,true)
    }

    private external fun historyInsightNative(rows: DoubleArray, signal: Int, hour: Int, slow: Boolean): DoubleArray?

    internal data class HistoryInsight(val download: SpeedInsight.Usual?, val upload: SpeedInsight.Usual?,
        val cause: Int, val usualSignal: Int, val positiveDownloads: Int)

    internal fun historyInsight(rows: DoubleArray, signal: Int, hour: Int, slow: Boolean): HistoryInsight? {
        if (!available || rows.size > 120 || rows.size % 6 != 0) return null
        val r = try { historyInsightNative(rows, signal, hour, slow) }
            catch (_: LinkageError) { null } catch (_: SecurityException) { null } ?: return null
        return decodeHistoryInsight(r, rows.size / 6)
    }

    internal fun decodeHistoryInsight(r: DoubleArray, count: Int): HistoryInsight? {
        if (r.size != 7 || count !in 0..20 || r[4] !in 0.0..4.0 || r[4] != r[4].toInt().toDouble() ||
            r[5] !in -126.0..0.0 || r[5] != r[5].toInt().toDouble() ||
            r[6] !in 0.0..count.toDouble() || r[6] != r[6].toInt().toDouble()) return null
        for (i in listOf(0, 2)) if (!(r[i].isNaN() && r[i+1].isNaN()) &&
            (!r[i].isFinite() || r[i] <= 0 || !r[i+1].isFinite() || r[i+1] < 0)) return null
        if ((r[6] >= 3) != !r[0].isNaN() || (r[4] == 1.0 && r[5] == 0.0)) return null
        fun usual(i: Int) = if (r[i].isNaN()) null else SpeedInsight.Usual(r[i], r[i+1])
        return HistoryInsight(usual(0), usual(2), r[4].toInt(), r[5].toInt(), r[6].toInt())
    }

    private external fun chooseServerNative(latencies:LongArray,history:DoubleArray):Int
    private external fun estimateDataNative(rows:DoubleArray,short:Boolean):Int

    internal fun chooseServer(latencies:LongArray,history:DoubleArray):Int? {
        if(!available||latencies.size !in 1..256||history.size!=latencies.size*10)return null
        val result=try{chooseServerNative(latencies,history)}
            catch(_:LinkageError){-1} catch(_:SecurityException){-1}
        return result.takeIf{it in latencies.indices}
    }
    internal fun estimateData(rows:DoubleArray,short:Boolean):Int? {
        if(!available||rows.size !in 2..20||rows.size%2!=0)return null
        val result=try{estimateDataNative(rows,short)}
            catch(_:LinkageError){-1} catch(_:SecurityException){-1}
        return result.takeIf{it>=10&&it%10==0}
    }

    private external fun latencyMetricsNative(samples: LongArray): DoubleArray?
    private external fun gaugeNative(state: LongArray, now: Long,total: Long,window: Long): Float
    private external fun uploadPolicyNative(kind: Int, previous: Int, nanos: Long, last: Int): Int

    internal fun latencyMetrics(samples: List<Long>): MeasurementReliability.Latency? {
        if (!available || samples.size > MAX_POINTS || samples.any { it !in -1L..86_400_000L }) return null
        val r = try { latencyMetricsNative(samples.toLongArray()) }
            catch (_: LinkageError) { null } catch (_: SecurityException) { null } ?: return null
        if (r.size != 4 || r[0] !in -1.0..86_400_000.0 || r[0] != r[0].toLong().toDouble() ||
            r[1] !in -1.0..86_400_000.0 || r[1] != r[1].toLong().toDouble() ||
            r[2] !in 0.0..86_400_000.0 || r[3] != r[3].toInt().toDouble() || r[3].toInt() !in 0..samples.size ||
            (r[3] < 2) != (r[0] == -1.0) || (r[3] == 0.0) != (r[1] == -1.0)) return null
        return MeasurementReliability.Latency(r[0].toLong().takeIf { it >= 0 }, r[1].toLong(), r[2], true)
    }

    internal fun gauge(state:LongArray,now:Long,total:Long,window:Long):Float? {
        if (!available || state.size != 129) return null
        val rate = try { gaugeNative(state,now,total,window) }
            catch (_: LinkageError) { Float.NaN } catch (_: SecurityException) { Float.NaN }
        return rate.takeIf { it.isFinite() && it >= 0f && state[0] in 1L..64L }
    }

    internal fun uploadPolicy(kind: Int, previous: Int, nanos: Long, last: Int = 0): Int? {
        if (!available) return null
        val size = try { uploadPolicyNative(kind,previous,nanos,last) }
            catch (_: LinkageError) { -1 } catch (_: SecurityException) { -1 }
        return size.takeIf { it in TransferTuning.MIN_UPLOAD_BYTES..TransferTuning.MAX_UPLOAD_BYTES }
    }
}
