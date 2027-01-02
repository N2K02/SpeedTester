package com.speedtester.app

/** Keep label and value readable without another measurement or layout animation. */
internal fun useSingleDashboardColumn(widthDp: Float, fontScale: Float): Boolean =
    widthDp < 280f || fontScale >= 1.3f

internal enum class SpeedDashboardStatus { GOOD, INFO, WARN, ERROR, NEUTRAL }

/** Only an actual finished result is success; save failure is a distinct warning. */
internal fun dashboardStatus(status: String, testing: Boolean, hasError: Boolean): SpeedDashboardStatus =
    when {
        hasError -> SpeedDashboardStatus.ERROR
        testing -> SpeedDashboardStatus.INFO
        status == "Test complete" -> SpeedDashboardStatus.GOOD
        status == "Test complete — history not saved" -> SpeedDashboardStatus.WARN
        else -> SpeedDashboardStatus.NEUTRAL
    }

internal fun detailUseSingleColumn(widthDp: Float, fontScale: Float, itemCount: Int): Boolean =
    widthDp < itemCount.coerceAtLeast(1) * 104f || fontScale >= 1.3f

internal fun qualityServiceColumns(widthDp: Float, fontScale: Float): Int = when {
    fontScale >= 1.3f || widthDp < 240f -> 1
    widthDp >= 480f -> 4
    else -> 2
}

internal fun qualityPathAsRows(widthDp: Float, fontScale: Float): Boolean =
    widthDp < 300f || fontScale >= 1.3f
