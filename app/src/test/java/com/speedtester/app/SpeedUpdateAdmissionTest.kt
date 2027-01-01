package com.speedtester.app

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeedUpdateAdmissionTest {
    @Test fun everyActiveOrPendingSessionBlocksAutomaticAndManualInstall() = runBlocking {
        val gate = SpeedUpdateAdmission({ 100 })
        for (label in listOf("ordinary", "quality", "arne", "discovery", "test-on-open",
            "mobile-consent", "arne-consent", "tile-accepted")) {
            val ticket = requireNotNull(gate.begin(label))
            assertFalse(gate.isIdleForAutomaticUpdate())
            assertFalse(gate.mayInstallManually())
            assertNull(gate.tryAcquireInstallLease())
            ticket.close()
            ticket.close()
            assertTrue(gate.isIdleForAutomaticUpdate())
        }
        val foreground = requireNotNull(gate.begin("foreground"))
        assertFalse(gate.isIdleForAutomaticUpdate())
        assertTrue(gate.mayInstallManually())
        foreground.close()
    }

    @Test fun pendingTileTransfersBeforeExpiryAndReservationDeniesNewActions() = runBlocking {
        var now = 100L
        val gate = SpeedUpdateAdmission({ now })
        assertTrue(gate.beginTileRequest())
        assertFalse(gate.isIdleForAutomaticUpdate())
        val accepted = requireNotNull(gate.begin("tile-accepted"))
        gate.consumeTileRequest()
        assertNull(gate.tryAcquireInstallLease())
        val consent = requireNotNull(gate.begin("mobile-consent"))
        accepted.close()
        assertNull(gate.tryAcquireInstallLease())
        val work = requireNotNull(gate.begin("ordinary"))
        consent.close()
        assertNull(gate.tryAcquireInstallLease())
        work.close()
        assertTrue(gate.beginTileRequest())
        now += TestRequest.VALID_MS
        assertFalse(gate.isIdleForAutomaticUpdate())
        now -= TestRequest.VALID_MS + 1
        assertFalse(gate.isIdleForAutomaticUpdate()) // clock regression fails closed
        now += TestRequest.VALID_MS * 2 + 2
        val lease = requireNotNull(gate.tryAcquireInstallLease())
        assertTrue(lease.isStillIdle())
        assertNull(gate.begin("ordinary"))
        assertNull(gate.begin("foreground"))
        assertFalse(gate.beginTileRequest())
        assertNull(gate.tryAcquireInstallLease())
        assertFalse(gate.mayInstallManually())
        lease.close()
        assertFalse(lease.isStillIdle())
        assertTrue(gate.isIdleForAutomaticUpdate())
        assertNotNull(gate.begin("ordinary"))
    }

    @Test fun simultaneousOperationAndInstallHaveOneWinner() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val gate = SpeedUpdateAdmission({ 0 })
                val start = CountDownLatch(1)
                val work = pool.submit<AutoCloseable?> { start.await(); gate.begin("quality") }
                val lease = pool.submit<AutoCloseable?> { start.await(); runBlocking { gate.tryAcquireInstallLease() } }
                start.countDown()
                val a = work.get()
                val b = lease.get()
                assertTrue((a == null) xor (b == null))
                a?.close(); b?.close()
            }
        } finally { pool.shutdownNow() }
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
        assertTrue(source("LiveUpdater.kt").contains("configureAutoInstall(SpeedUpdateAdmission.shared)"))
        assertTrue(source("SpeedTesterApplication.kt").contains("LiveUpdater.init(this)"))
        val manifest = listOf(File("app/src/main/AndroidManifest.xml"),File("src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertEquals(1, Regex("rikka.shizuku.ShizukuProvider").findAll(manifest).count())
        assertTrue(manifest.contains("android.permission.INTERACT_ACROSS_USERS_FULL"))
    }
}
