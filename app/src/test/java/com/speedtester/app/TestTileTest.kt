package com.speedtester.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TestTileTest {
    private val root = listOf(File("app/src/main"), File("src/main")).first { it.isDirectory }

    @Test fun oneTapStartsOneTest() {
        val request = TestRequest()
        assertFalse(request.take(null, now = 10))
        val key = request.ask(now = 1_000)
        assertTrue(request.take(key, now = 1_400))
        assertFalse(request.take(key, now = 1_500))
    }

    @Test fun aCancelledUnlockStartsNothingWhenTheAppIsOpenedLater() {
        val request = TestRequest()
        request.ask(now = 1_000)
        // The tile's launch never came; the app's icon was tapped seconds later.
        assertFalse(request.take(null, now = 6_000))
        assertFalse(request.take("", now = 7_000))
    }

    @Test fun theTileStillWinsWhenTheAppReturnsByItselfFirst() {
        val request = TestRequest()
        val key = request.ask(now = 1_000)
        // Behind the lock screen SpeedTester was the open app, so it resumes before the launch arrives.
        assertFalse(request.take(null, now = 4_000))
        assertTrue(request.take(key, now = 4_050))
    }

    @Test fun aNewTapReplacesTheCancelledOne() {
        val request = TestRequest()
        val cancelled = request.ask(now = 1_000)
        val key = request.ask(now = 5_000)
        assertFalse(request.take(cancelled, now = 5_500))
        assertTrue(request.take(key, now = 5_600))
    }

    @Test fun anOldTapIsForgotten() {
        val request = TestRequest()
        val key = request.ask(now = 1_000)
        assertFalse(request.take(key, now = 1_001 + TestRequest.VALID_MS))
        assertFalse(request.take(key, now = 1_002))
    }

    @Test fun keysCannotBeGuessedOrRepeated() {
        val request = TestRequest()
        val keys = List(100) { request.ask(now = 1_000) }
        assertEquals(100, keys.toSet().size)
        assertTrue(keys.all { it.length >= 32 })
    }

    @Test fun theTestStartsAsSoonAsAServerIsKnown() {
        assertEquals(TileStart.WAIT, TileStart.next(testing = false, serverReady = false, searchFailed = false, searchedAgain = false))
        assertEquals(TileStart.START, TileStart.next(testing = false, serverReady = true, searchFailed = false, searchedAgain = false))
    }

    @Test fun aRunningTestIsLeftAlone() {
        assertEquals(TileStart.GIVE_UP, TileStart.next(testing = true, serverReady = true, searchFailed = false, searchedAgain = false))
    }

    @Test fun aFailedSearchIsRepeatedOnce() {
        assertEquals(TileStart.SEARCH_AGAIN, TileStart.next(testing = false, serverReady = false, searchFailed = true, searchedAgain = false))
        assertEquals(TileStart.GIVE_UP, TileStart.next(testing = false, serverReady = false, searchFailed = true, searchedAgain = true))
    }

    @Test fun theTileUsesTheStartButtonsPathAndItsOwnKey() {
        val main = File(root, "java/com/speedtester/app/MainActivity.kt").readText()
        assertTrue(main.contains("askOrStart(); onTestHandled()"))
        assertTrue(main.contains("SpeedUpdateAdmission.shared.begin(\"tile-accepted\")"))
        assertTrue(main.contains("SpeedUpdateAdmission.shared.consumeTileRequest()"))
        // The only thing the launch carries is the one-time key, and only launches are asked for it.
        val tile = File(root, "java/com/speedtester/app/TestTileService.kt").readText()
        assertEquals(1, tile.split("putExtra(").size - 1)
        assertTrue(tile.contains("putExtra(TestRequest.EXTRA_KEY, TestRequest.fromTile.ask("))
        assertTrue(main.substringAfter("override fun onNewIntent(").substringBefore("}").contains("takeTileRequest(intent)"))
        assertFalse(main.substringAfter("override fun onResume(").substringBefore("}").contains("TestRequest"))
        val manifest = File(root, "AndroidManifest.xml").readText()
        assertTrue(manifest.substringAfter(".TestTileService").substringBefore("</service>")
            .contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
        // The tile must reach the open screen, not stack a second one on it.
        assertTrue(manifest.contains("android:launchMode=\"singleTop\""))
    }
}
