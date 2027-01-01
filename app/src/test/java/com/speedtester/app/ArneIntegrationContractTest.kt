package com.speedtester.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ArneIntegrationContractTest{
    private fun source(name:String):String{
        val rel="com/speedtester/app/"+name
        return listOf(File("app/src/main/java",rel),File("src/main/java",rel)).firstOrNull{it.isFile}?.readText()
            ?:error("Missing "+rel)
    }
    @Test fun manualConsentAndNoAutomationRoute(){
        val main=source("MainActivity.kt");val dialog=source("ArneLinkTestDialog.kt")
        assertTrue(main.contains("if (!testing && arneEndpoint == null)"))
        assertTrue(main.contains("SpeedUpdateAdmission.shared.begin(\"arne-consent\")"))
        assertTrue(main.contains("if (arneTicket != null) arneEndpoint = it"))
        assertTrue(dialog.contains("SpeedUpdateAdmission.shared.begin(\"arne\")"))
        assertTrue(dialog.contains("invokeOnCompletion { admission.close() }"))
        assertTrue(main.contains("ArneLinkTestDialog(context, endpoint, lifecycleOwner.lifecycle"))
        assertEquals(1,Regex("ArneLinkTestDialog\\(").findAll(main).count())
        assertTrue(main.contains("if (automation.testOnOpen && onWifi && !isMetered(context)) startTest()"))
        assertTrue(dialog.contains("Allow mobile & start"))
        assertTrue(dialog.contains("mobile application payload"))
        assertTrue(dialog.contains("Actual billed/wire data may be higher"))
        assertTrue(dialog.contains("Lifecycle.Event.ON_PAUSE||event==Lifecycle.Event.ON_STOP"))
        assertTrue(dialog.contains("probe?.close();job?.cancel()"))
    }
    @Test fun standardStopTargetStaysInPlaceWithDiagnosticDisabled(){
        val bar=source("MainActivity.kt").substringAfter("// Always in reach,").substringBefore("NavigationBar(containerColor")
        assertTrue(bar.contains("if (activeTab == 0) Column("))
        assertTrue(bar.contains("if (testing) OutlinedButton("))
        assertTrue(bar.contains("} else Button("))
        assertEquals(2,Regex("height\\(58\\.dp\\)").findAll(bar).count())
        assertTrue(bar.indexOf("TextButton(")>bar.indexOf("START TEST"))
        assertTrue(bar.contains("enabled = !testing && arneEndpoint == null"))
        assertTrue(bar.contains("if (!testing) selectedServerLive?.let"))
    }
    @Test fun boundedPerLinkTransportAndExplicitResults(){
        val probe=source("ArneLinkProbe.kt")
        assertTrue(probe.contains("withContext(Dispatchers.IO)"))
        assertTrue(probe.contains("AndroidMeasurementRoutes.acquire"))
        assertTrue(probe.contains("MeasurementRoute.MOBILE !in links || mobileConsent"))
        assertTrue(probe.contains("routes.speedTransport()"))
        assertTrue(probe.contains("if(result.acknowledgedUpload<=0)"))
        assertTrue(probe.contains("ArneSpeedPhase.result(start,end,direction)"))
        assertTrue(probe.contains("finally{close()}"))
        assertTrue(probe.contains("active_requests="))
        assertTrue(probe.contains("acknowledged_upload="))
        assertFalse(probe.contains("bindProcessToNetwork"))
        assertFalse(probe.contains("GlobalScope"))
        assertFalse(probe.contains("url.toString()"))
    }
}
