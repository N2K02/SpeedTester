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

/**
 * The tile's wish for a test. It stays inside the app's own process: with an extra on the launch
 * intent, any other app could start tests and use up data.
 */
internal class TestRequest {
    private var askedAt = NONE

    fun ask(now: Long) { askedAt = now }

    /** True once per tap, and only soon after it: an unlock that was cancelled must not start a test later. */
    fun take(now: Long): Boolean {
        val fresh = askedAt != NONE && now - askedAt in 0..VALID_MS
        askedAt = NONE
        return fresh
    }

    companion object {
        const val VALID_MS = 60_000L
        private const val NONE = -1L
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
        TestRequest.fromTile.ask(SystemClock.elapsedRealtime())
        val intent = Intent(this, MainActivity::class.java)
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
