package com.speedtester.app

import dev.n2k02.networkcore.MeasurementDirection
import dev.n2k02.networkcore.MeasurementMode
import dev.n2k02.networkcore.MeasurementRoute
import dev.n2k02.networkcore.MeasurementSnapshot

/** App-side adapter for opt-in ARNE measurements. Ordinary SpeedEngine's
 * default route, existing saturation/warmup and confirmed-upload accounting
 * remain unchanged. A phase passes two common native monotonic snapshots
 * taken at the actual measurement window boundaries. */
internal object ArneSpeedPhase {
    fun selectedRoutes(mode:MeasurementMode):List<MeasurementRoute> = when(mode){
        MeasurementMode.WIFI_ONLY -> listOf(MeasurementRoute.WIFI)
        MeasurementMode.MOBILE_ONLY -> listOf(MeasurementRoute.MOBILE)
        MeasurementMode.COMBINED -> listOf(MeasurementRoute.WIFI,MeasurementRoute.MOBILE)
        MeasurementMode.DEFAULT -> emptyList() // do not replace ordinary transport
    }
    fun routeForWorker(mode:MeasurementMode,workerNumber:Int):MeasurementRoute {
        require(workerNumber>=1)
        val routes=selectedRoutes(mode);require(routes.isNotEmpty())
        return routes[(workerNumber-1)%routes.size]
    }
    data class LinkResult(val route:MeasurementRoute,val payloadBytes:Long,val payloadMbps:Double)
    data class Result(val durationNs:Long,val links:List<LinkResult>,val aggregatePayloadMbps:Double)
    fun result(start:MeasurementSnapshot,end:MeasurementSnapshot,direction:MeasurementDirection):Result?{
        if(direction==MeasurementDirection.TCP_PROBE||start.mode!=end.mode||start.startedNs!=end.startedNs||
            start.sealed||start.stopped!=null||end.stopped!=null||end.sampledNs<=start.sampledNs)return null
        val routes=selectedRoutes(start.mode);if(routes.isEmpty())return null
        val elapsed=end.sampledNs-start.sampledNs
        fun payload(s:MeasurementSnapshot,r:MeasurementRoute):Long{
            val counters=s.route(r)
            return if(direction==MeasurementDirection.UPLOAD)counters.acknowledgedUpload else counters.receivedPayload
        }
        val excluded=MeasurementRoute.entries.filterNot{it in routes}
        if(excluded.any{payload(end,it)!=payload(start,it)})return null
        val links=routes.map{route->
            val from=payload(start,route);val to=payload(end,route)
            if(from<0||to<=from)return null // combined result requires both measured links
            val bytes=to-from
            LinkResult(route,bytes,bytes.toDouble()*8000.0/elapsed.toDouble())
        }
        return Result(elapsed,links,links.sumOf{it.payloadMbps})
    }
}
