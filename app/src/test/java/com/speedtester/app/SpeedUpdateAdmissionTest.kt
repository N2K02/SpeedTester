package com.speedtester.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SpeedUpdateAdmissionTest {
    @Test fun everyActiveOrPendingSessionBlocksManualInstall() {
        val gate = SpeedUpdateAdmission({ 100 })
        assertTrue(gate.mayInstallManually())
        val foreground = requireNotNull(gate.begin("foreground"))
        assertTrue(gate.mayInstallManually())
        for (label in listOf("ordinary", "quality", "arne", "discovery", "test-on-open",
            "mobile-consent", "arne-consent", "tile-accepted")) {
            val ticket = requireNotNull(gate.begin(label))
            assertFalse(gate.mayInstallManually())
            ticket.close()
            ticket.close()
            assertTrue(gate.mayInstallManually())
        }
        foreground.close()
    }

    @Test fun tileRequestBlocksUntilConsumedOrExpiredIncludingClockRegression() {
        var now = 100L
        val gate = SpeedUpdateAdmission({ now })
        assertTrue(gate.beginTileRequest())
        assertFalse(gate.mayInstallManually())
        val accepted = requireNotNull(gate.begin("tile-accepted"))
        gate.consumeTileRequest()
        assertFalse(gate.mayInstallManually())
        val consent = requireNotNull(gate.begin("mobile-consent"))
        accepted.close()
        assertFalse(gate.mayInstallManually())
        consent.close()
        assertTrue(gate.mayInstallManually())
        assertTrue(gate.beginTileRequest())
        now += TestRequest.VALID_MS
        assertFalse(gate.mayInstallManually())
        now -= TestRequest.VALID_MS + 1
        assertFalse(gate.mayInstallManually())
        now += TestRequest.VALID_MS * 2 + 2
        assertTrue(gate.mayInstallManually())
    }

    private fun source(name: String) = listOf(
        File("src/main/java/com/speedtester/app/$name"),
        File("app/src/main/java/com/speedtester/app/$name"),
    ).first { it.exists() }.readText()

    @Test fun productionEntryPointsUseSameGuardAndCompletionNotOnlyUiFlags() {
        val main = source("MainActivity.kt")
        for (label in listOf("foreground", "tile-accepted", "discovery", "ordinary", "mobile-consent", "arne-consent", "test-on-open"))
            assertTrue(main.contains("SpeedUpdateAdmission.shared.begin(\"$label\")"))
        assertTrue(main.contains("testJob.invokeOnCompletion"))
        assertTrue(main.contains("admission.close()"))
        assertTrue(source("NetworkQualityPage.kt").contains("SpeedUpdateAdmission.shared.begin(\"quality\")"))
        assertTrue(source("ArneLinkTestDialog.kt").contains("SpeedUpdateAdmission.shared.begin(\"arne\")"))
        assertTrue(source("NetworkQualityPage.kt").contains("invokeOnCompletion { admission.close() }"))
        assertTrue(source("ArneLinkTestDialog.kt").contains("invokeOnCompletion { admission.close() }"))
        assertTrue(source("TestTileService.kt").contains("SpeedUpdateAdmission.shared.beginTileRequest()"))
        assertFalse(source("LiveUpdater.kt").contains("configureAutoInstall"))
        assertFalse(source("LiveUpdater.kt").contains("autoInstallRunning"))
        assertTrue(source("LiveUpdater.kt").contains("SpeedUpdateAdmission.shared.mayInstallManually()"))
        assertTrue(source("SpeedTesterApplication.kt").contains("LiveUpdater.init(this)"))
        val manifest = listOf(File("app/src/main/AndroidManifest.xml"),File("src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertFalse(manifest.contains("rikka.shizuku.ShizukuProvider"))
        assertFalse(manifest.contains("android.permission.INTERACT_ACROSS_USERS_FULL"))
    }
}
