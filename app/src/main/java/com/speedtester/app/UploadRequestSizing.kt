package com.speedtester.app

import java.util.concurrent.atomic.AtomicInteger

/** A learned HTTP 413 limit lasts for this server's upload phase only. */
internal class UploadPhaseCeiling {
    private val value = AtomicInteger(TransferTuning.MAX_UPLOAD_BYTES)
    fun current(): Int = value.get()

    // Rejections for requests already larger than a newer limit are stale evidence.
    // Never let concurrent, delayed success or failure raise the ceiling.
    fun reject(requestBytes: Int, fallbackBytes: Int): Int = value.updateAndGet { current ->
        if (requestBytes <= current) minOf(current, fallbackBytes) else current
    }
}

/** One worker's time-based sizing and the shared phase's rejection ceiling. */
internal class UploadRequestSizing(private val phaseCeiling: UploadPhaseCeiling = UploadPhaseCeiling()) {
    private var preferred = TransferTuning.MIN_UPLOAD_BYTES
    private var lastAccepted = 0

    fun requestBytes(remainingNanos: Long): Int =
        TransferTuning.uploadBytesForRemaining(preferred, remainingNanos).coerceAtMost(phaseCeiling.current())

    /**
     * Returns true for accepted payload, false for recoverable HTTP 413.
     * A current rejection lowers the ceiling; an in-flight stale rejection cannot raise it.
     */
    fun onResponse(code: Int, requestBytes: Int, elapsedNanos: Long): Boolean {
        if (code in 200..299) {
            lastAccepted = requestBytes
            preferred = TransferTuning.nextUploadBytes(requestBytes, elapsedNanos).coerceAtMost(phaseCeiling.current())
            return true
        }
        if (code == 413 && requestBytes > TransferTuning.MIN_UPLOAD_BYTES) {
            val fallback = NativeThroughput.uploadPolicy(2, requestBytes, 0L, lastAccepted) ?: lastAccepted.takeIf { it in TransferTuning.MIN_UPLOAD_BYTES until requestBytes }
                ?: (requestBytes / 2).coerceAtLeast(TransferTuning.MIN_UPLOAD_BYTES)
            preferred = phaseCeiling.reject(requestBytes, fallback)
            return false
        }
        error("Ookla upload endpoint returned HTTP $code")
    }
}
