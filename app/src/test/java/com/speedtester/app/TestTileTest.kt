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
        assertFalse(request.take(now = 10))
        request.ask(now = 1_000)
        assertTrue(request.take(now = 1_400))
        assertFalse(request.take(now = 1_500))
    }

    @Test fun anOldTapIsForgotten() {
        val request = TestRequest()
        request.ask(now = 1_000)
        assertFalse(request.take(now = 1_001 + TestRequest.VALID_MS))
        assertFalse(request.take(now = 1_002))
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

    @Test fun theTileUsesTheStartButtonsPathAndNoIntentExtra() {
        val main = File(root, "java/com/speedtester/app/MainActivity.kt").readText()
        assertTrue(main.contains("onTestHandled(); askOrStart()"))
        assertFalse(File(root, "java/com/speedtester/app/TestTileService.kt").readText().contains("putExtra"))
        val manifest = File(root, "AndroidManifest.xml").readText()
        assertTrue(manifest.substringAfter(".TestTileService").substringBefore("</service>")
            .contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
        // The tile must reach the open screen, not stack a second one on it.
        assertTrue(manifest.contains("android:launchMode=\"singleTop\""))
    }
}
