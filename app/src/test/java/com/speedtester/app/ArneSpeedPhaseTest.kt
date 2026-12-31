package com.speedtester.app
import dev.n2k02.networkcore.*
import org.junit.Assert.*
import org.junit.Test
class ArneSpeedPhaseTest {
    private fun counters(rx:Long=0,sent:Long=0,ack:Long=0)=PayloadCounters(rx,sent,ack,0,0,0,0,0,0,0)
    @Test fun strictRoutesAndDefaultPathUnaffected(){
        assertEquals(MeasurementRoute.WIFI,ArneSpeedPhase.routeForWorker(MeasurementMode.COMBINED,1))
        assertEquals(MeasurementRoute.MOBILE,ArneSpeedPhase.routeForWorker(MeasurementMode.COMBINED,2))
        assertEquals(MeasurementRoute.WIFI,ArneSpeedPhase.routeForWorker(MeasurementMode.COMBINED,3))
        assertEquals(MeasurementRoute.MOBILE,ArneSpeedPhase.routeForWorker(MeasurementMode.MOBILE_ONLY,1))
        assertTrue(ArneSpeedPhase.selectedRoutes(MeasurementMode.DEFAULT).isEmpty())
    }
    @Test fun commonWindowAndAcknowledgedUploadOnly(){
        val zero=counters()
        val start=MeasurementSnapshot(MeasurementMode.COMBINED,100,100,false,null,1000000,0,zero,zero,zero)
        val end=start.copy(sampledNs=1_000_000_100,wifi=counters(1_000_000,2_000_000,750_000),mobile=counters(500_000,4_000_000,250_000))
        val down=requireNotNull(ArneSpeedPhase.result(start,end,MeasurementDirection.DOWNLOAD))
        assertEquals(12.0,down.aggregatePayloadMbps,0.0)
        assertEquals(listOf(8.0,4.0),down.links.map{it.payloadMbps})
        val up=requireNotNull(ArneSpeedPhase.result(start,end,MeasurementDirection.UPLOAD))
        assertEquals(8.0,up.aggregatePayloadMbps,0.0)
        assertEquals(listOf(6.0,2.0),up.links.map{it.payloadMbps})
        assertNull(ArneSpeedPhase.result(start,end.copy(mobile=zero),MeasurementDirection.DOWNLOAD))
        assertNull(ArneSpeedPhase.result(start,end.copy(stopped=MeasurementStop.ROUTE_CHANGED),MeasurementDirection.DOWNLOAD))
        assertNull(ArneSpeedPhase.result(start,end.copy(startedNs=99),MeasurementDirection.DOWNLOAD))
        assertNull(ArneSpeedPhase.result(start,end.copy(sampledNs=100),MeasurementDirection.DOWNLOAD))
        assertNull(ArneSpeedPhase.result(start,end.copy(default=counters(1)),MeasurementDirection.DOWNLOAD))
        assertNull(ArneSpeedPhase.result(start,end,MeasurementDirection.TCP_PROBE))
    }
    @Test fun fixedMobilePayloadReservationMatchesPlan(){
        assertEquals(ArneLinkProbe.MOBILE_PAYLOAD_CAP,
            (ArneLinkProbe.DOWNLOAD_CHUNK+ArneLinkProbe.UPLOAD_CHUNK)*ArneLinkProbe.WORKERS_PER_LINK)
        assertTrue(ArneLinkProbe.MOBILE_PAYLOAD_CAP<=ArneLinkProbe.DAILY_MOBILE_PAYLOAD_CAP)
        assertTrue(ArneLinkProbe.DAILY_MOBILE_PAYLOAD_CAP<=ArneLinkProbe.MONTHLY_MOBILE_PAYLOAD_CAP)
    }
}
