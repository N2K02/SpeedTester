package com.speedtester.app

import android.content.Context
import dev.n2k02.networkcore.AndroidMeasurementRoutes
import dev.n2k02.networkcore.MeasurementMode
import dev.n2k02.networkcore.MeasurementDirection
import dev.n2k02.networkcore.MeasurementRoute
import dev.n2k02.networkcore.MeasurementSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Explicit manual, bounded ARNE comparison. Ordinary SpeedEngine saturation,
 * auto-start and history are unchanged. Two parallel transfers per selected link
 * in each phase, identical common monotonic windows; cap is payload, NOT wire. */
internal class ArneLinkProbe : Closeable {
    companion object {
        const val DOWNLOAD_CHUNK = 4L * 1024 * 1024
        const val UPLOAD_CHUNK = 1024 * 1024
        const val WORKERS_PER_LINK = 2
        const val MOBILE_PAYLOAD_CAP = 10L * 1024 * 1024
        const val DAILY_MOBILE_PAYLOAD_CAP = 30L * 1024 * 1024
        const val MONTHLY_MOBILE_PAYLOAD_CAP = 300L * 1024 * 1024
        private const val DURATION_NS = 90_000_000_000L
    }
    data class Result(val down:ArneSpeedPhase.Result,val up:ArneSpeedPhase.Result,
        val latencyNs:Map<MeasurementRoute,Long?>,val reservedMobilePayload:Long)
    private val active=AtomicBoolean(false)
    private val closed=AtomicBoolean(false)
    private val routesRef=AtomicReference<AndroidMeasurementRoutes?>(null)
    override fun close(){closed.set(true);active.set(false);routesRef.getAndSet(null)?.close()}
    private fun checkActive(){if(!active.get())throw IOException("ARNE test stopped")}
    suspend fun run(context:Context,mode:MeasurementMode,server:URI,mobileConsent:Boolean,
                    foreground:()->Boolean,onLog:(String)->Unit):Result = withContext(Dispatchers.IO) {
        require(server.scheme.equals("https",true)&&server.host!=null&&server.userInfo==null)
        val links=ArneSpeedPhase.selectedRoutes(mode)
        require(links.isNotEmpty())
        require(MeasurementRoute.MOBILE !in links || mobileConsent)
        if(closed.get()||!active.compareAndSet(false,true))throw IOException("ARNE test already active")
        val port=if(server.port>0)server.port else 443
        val downloadPath=server.path.substringBeforeLast("/","")+"/random4000x4000.jpg"
        fun url(path:String):URL=URI("https",null,server.host,server.port,path,
            "nocache="+java.util.UUID.randomUUID(),null).toURL()
        try {
            checkActive()
            val payload=ByteArray(UPLOAD_CHUNK).also{SecureRandom().nextBytes(it)}
            val routes=AndroidMeasurementRoutes.acquire(context,mode,true,mobileConsent,DURATION_NS,
                MOBILE_PAYLOAD_CAP,DAILY_MOBILE_PAYLOAD_CAP,MONTHLY_MOBILE_PAYLOAD_CAP,
                {active.get()&&foreground()})
            routesRef.set(routes)
            if(!active.get()){routes.close();throw IOException("ARNE test stopped")}
            val meter=routes.measurement
            val transport=routes.speedTransport()
            // TCP only, separately per route; perform before mobile payload cap exhausted.
            val latency=coroutineScope{
                links.map{route->async(Dispatchers.IO){
                    try{
                        val probes=(1..3).mapNotNull{checkActive();transport.tcpLatency(route,server.host,port)}
                        route to probes.takeIf{it.isNotEmpty()}?.average()?.toLong()
                    }catch(e:Exception){close();throw e}
                }}.awaitAll().toMap()
            }
            fun log(direction:MeasurementDirection,start:MeasurementSnapshot,end:MeasurementSnapshot,
                    result:ArneSpeedPhase.Result){
                for (link in result.links){
                    val a=start.route(link.route);val b=end.route(link.route)
                    onLog("ARNE_DIAGNOSTIC route="+link.route+" direction="+direction+
                        " payload_bytes="+link.payloadBytes+" window_ns="+result.durationNs+
                        " received_payload="+(b.receivedPayload-a.receivedPayload)+
                        " sent_payload="+(b.sentPayload-a.sentPayload)+
                        " acknowledged_upload="+(b.acknowledgedUpload-a.acknowledgedUpload)+
                        " active_requests="+b.activeRequests+" reserved_mobile_payload="+b.reservedMobilePayload)
                }
            }
            suspend fun phase(direction:MeasurementDirection):ArneSpeedPhase.Result{
                checkActive()
                val start=meter.snapshot()
                coroutineScope {
                    (1..links.size*WORKERS_PER_LINK).map{worker->async(Dispatchers.IO){
                        try{
                            checkActive()
                            val route=ArneSpeedPhase.routeForWorker(mode,worker)
                            when(direction){
                                MeasurementDirection.DOWNLOAD->transport.download(route,url(downloadPath),
                                    DOWNLOAD_CHUNK,TransferTuning::validDownloadType)
                                MeasurementDirection.UPLOAD->{
                                    val result=transport.upload(route,url(server.path),payload,UPLOAD_CHUNK,
                                        {status,_,_->status in 200..299})
                                    if(result.acknowledgedUpload<=0)throw IOException("Server did not acknowledge upload")
                                    result
                                }
                                else->error("Non-transfer phase")
                            }
                        }catch(e:Exception){close();throw e}
                    }}.awaitAll()
                }
                val end=meter.snapshot()
                val result=ArneSpeedPhase.result(start,end,direction)
                    ?:throw IOException("Incomplete or mixed-route ARNE result")
                log(direction,start,end,result)
                return result
            }
            val down=phase(MeasurementDirection.DOWNLOAD)
            val up=phase(MeasurementDirection.UPLOAD)
            val final=meter.seal()
            check(final.stopped==null)
            Result(down,up,latency,final.mobileReservedPayload)
        }finally{close()}
    }
}
