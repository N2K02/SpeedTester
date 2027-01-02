package com.speedtester.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the parts of the automatic behaviour that only show in the screen code. */
class AutomationContractTest {
    private val root = listOf(File("app/src/main"), File("src/main")).first { it.isDirectory }
    private val main = File(root, "java/com/speedtester/app/MainActivity.kt").readText()

    @Test fun aRunningTestCanBeStoppedAndKeepsTheScreenOn() {
        assertTrue(main.contains("runningTest?.cancel()"))
        assertTrue(main.contains("runningTest = testJob"))
        assertTrue(main.contains("status = \"Test stopped\""))
        assertTrue(main.contains("view.keepScreenOn = testing"))
    }

    @Test fun mobileDataIsNeverUsedWithoutAskingFirst() {
        assertTrue(main.contains("if (automation.askOnMetered && isMetered(context))"))
        assertTrue(main.contains("consentTicket = SpeedUpdateAdmission.shared.begin(\"mobile-consent\")"))
        assertTrue(main.contains("if (consentTicket != null) askMobileData = true"))
        assertTrue(main.contains("startTest()\n                consentTicket?.close()"))
        assertTrue(main.contains("automation.testOnOpen && onWifi && !isMetered(context)"))
    }

    @Test fun pickingAServerByHandWins() {
        assertTrue(main.contains("automation.automaticServer = false; selectedServer = candidate"))
    }

    @Test fun theLocalNetworkPermissionIsDeclared() {
        assertTrue(File(root, "AndroidManifest.xml").readText().contains(LocalNetworkAccess.PERMISSION))
    }
}
