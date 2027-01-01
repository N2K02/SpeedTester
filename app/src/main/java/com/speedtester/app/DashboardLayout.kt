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
