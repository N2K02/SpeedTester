package com.speedtester.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import java.util.UUID

/**
 * The tile's wish for a test, tied to the launch that the tile itself asked for. The tap makes a
 * random one-time key that only that launch carries. When the unlock is cancelled the launch never
 * happens, so opening the app some other way finds no key and starts nothing. Other apps can't
 * start tests and use up data either: they can't know the key.
 */
internal class TestRequest(private val newKey: () -> String = { UUID.randomUUID().toString() }) {
    private var key: String? = null
    private var askedAt = 0L

    /** The key to send along with the launch. A new tap replaces an unanswered one. */
    @Synchronized
    fun ask(now: Long): String = newKey().also { key = it; askedAt = now }

    /**
     * True once per tap, for the launch with the tap's key and only soon after it. Any other launch
     * leaves the wish alone: the app can come to the front by itself just before the tile's launch.
     */
    @Synchronized
    fun take(launchKey: String?, now: Long): Boolean {
        if (launchKey == null || launchKey != key) return false
        key = null
        return now - askedAt in 0..VALID_MS
    }

    companion object {
        const val VALID_MS = 60_000L
        const val EXTRA_KEY = "com.speedtester.app.TILE_KEY"
        val fromTile = TestRequest()
    }
}

/** What to do about the tile's wish, given what the app knows so far. */
internal enum class TileStart {
    START, WAIT, SEARCH_AGAIN, GIVE_UP;

    companion object {
        fun next(testing: Boolean, serverReady: Boolean, searchFailed: Boolean, searchedAgain: Boolean) = when {
            testing -> GIVE_UP // One is running already; Home shows it.
            serverReady -> START
            !searchFailed -> WAIT
            // The app may have been opened without internet; look once more before leaving it there.
            !searchedAgain -> SEARCH_AGAIN
            else -> GIVE_UP
        }
    }
}

/** Quick Settings tile: opens SpeedTester and starts a speed test in one tap. */
class TestTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = LABEL
            state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) subtitle = "Tap to start"
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        if (!SpeedUpdateAdmission.shared.beginTileRequest()) {
            Toast.makeText(this, SpeedUpdateAdmission.WAIT_MESSAGE, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(TestRequest.EXTRA_KEY, TestRequest.fromTile.ask(SystemClock.elapsedRealtime()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // On a locked phone Android asks to unlock first.
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        const val LABEL = "Speed test"

        /** Android's own "Add tile" question, so the tile needn't be dragged in by hand. */
        fun requestAdd(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(context, TestTileService::class.java), LABEL,
                Icon.createWithResource(context, R.drawable.ic_tile_speed), context.mainExecutor,
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                    Toast.makeText(context, "The tile is already in Quick Settings", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
