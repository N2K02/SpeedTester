package com.speedtester.app

import android.os.SystemClock

/**
 * One process-local admission lock shared by every owned test and pending
 * action. Foreground interaction conservatively counts as active, even before
 * a test starts; background work retains its own ticket until actual teardown.
 * Manual installation is allowed only when no test or pending action is active.
 */
internal class SpeedUpdateAdmission(
    private val clock: () -> Long,
    private val diagnostic: (String) -> Unit = {},
) {
    private val lock = Any()
    private var next = 0L
    private val work = mutableMapOf<Long, String>()
    private var tileAskedAt: Long? = null

    internal fun begin(label: String): AutoCloseable? = synchronized(lock) {
        val id = ++next
        work[id] = label
        diagnostic("BEGIN $label pending=${work.size}")
        AutoCloseable {
            synchronized(lock) {
                if (work.remove(id) != null) diagnostic("END $label pending=${work.size} idle=${idleLocked()}")
            }
        }
    }

    /** The tile request exists before Android launches/unlocks the Activity.
     * Expiry follows TestRequest's same monotonic timeout, with no timer/wake. */
    internal fun beginTileRequest(): Boolean = synchronized(lock) {
        tileAskedAt = clock()
        diagnostic("BEGIN tile-request")
        true
    }

    internal fun consumeTileRequest() = synchronized(lock) {
        tileAskedAt = null
        diagnostic("END tile-request")
    }

    private fun tileClearLocked(): Boolean = tileAskedAt?.let {
        val elapsed = clock() - it
        elapsed > TestRequest.VALID_MS
    } ?: true

    private fun idleLocked(): Boolean = work.isEmpty() && tileClearLocked()

    // An explicit manual installer may be opened from a visible Updates page,
    // but never while a test, pending consent or tile request is active.
    internal fun mayInstallManually(): Boolean = synchronized(lock) {
        work.values.all { it == "foreground" } && tileClearLocked()
    }

    companion object {
        val shared = SpeedUpdateAdmission(SystemClock::elapsedRealtime) {
            AppLog.add("UPDATE-GUARD", it)
        }
        const val WAIT_MESSAGE = "An active operation prevented the request. Please retry."
    }
}
