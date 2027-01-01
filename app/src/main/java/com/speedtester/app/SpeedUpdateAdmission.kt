package com.speedtester.app

import android.os.SystemClock
import dev.n2k02.updater.UpdateAutoInstallGuard
import dev.n2k02.updater.UpdateAutoInstallLease

/**
 * One process-local admission lock shared by every owned test and pending
 * action. Foreground interaction conservatively counts as active, even before
 * a test starts; background work retains its own ticket until actual teardown.
 * A final install reservation denies new work rather than stopping active work.
 */
internal class SpeedUpdateAdmission(
    private val clock: () -> Long,
    private val diagnostic: (String) -> Unit = {},
) : UpdateAutoInstallGuard {
    private val lock = Any()
    private var next = 0L
    private val work = mutableMapOf<Long, String>()
    private var reserved: Long? = null
    private var tileAskedAt: Long? = null

    internal fun begin(label: String): AutoCloseable? = synchronized(lock) {
        if (reserved != null) return@synchronized null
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
        if (reserved != null) return@synchronized false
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
        reserved == null && work.values.all { it == "foreground" } && tileClearLocked()
    }

    override suspend fun isIdleForAutomaticUpdate(): Boolean = synchronized(lock) {
        reserved == null && idleLocked()
    }

    override suspend fun tryAcquireInstallLease(): UpdateAutoInstallLease? = synchronized(lock) {
        if (reserved != null || !idleLocked()) return@synchronized null
        val id = ++next
        reserved = id
        object : UpdateAutoInstallLease {
            override suspend fun isStillIdle(): Boolean = synchronized(lock) {
                reserved == id && idleLocked()
            }
            override fun close() {
                synchronized(lock) { if (reserved == id) reserved = null }
            }
        }
    }

    companion object {
        val shared = SpeedUpdateAdmission(SystemClock::elapsedRealtime) {
            AppLog.add("UPDATE-GUARD", it)
        }
        const val WAIT_MESSAGE = "Installing an app update. Retry after installation finishes."
    }
}
