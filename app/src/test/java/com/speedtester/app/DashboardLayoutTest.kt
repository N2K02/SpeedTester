package com.speedtester.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTest {
    private fun source(name: String): String {
        val path = "com/speedtester/app/$name"
        return listOf(File("src/main/java", path), File("app/src/main/java", path))
            .first { it.isFile }.readText()
    }

    @Test fun actualDashboardPreservesProductionStateAndNavigation() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("N2K02Theme { N2K02DashboardTheme {"))
        assertTrue(main.contains("N2K02DashboardSectionHeader("))
        assertTrue(main.contains("N2K02DashboardStatusChip("))
        assertTrue(main.contains("N2K02DashboardMetricGrid("))
        assertTrue(main.contains("needleSpeedMbps = gauge.needleMbps"))
        assertTrue(main.contains("SpeedRatePresentation.shown("))
        assertTrue(main.indexOf("SpeedRateCards(") < main.indexOf("SpeedometerDial("))
    }

    @Test fun statusDoesNotInventSuccessBeforeACompleteResult() {
        assertEquals(SpeedDashboardStatus.GOOD, dashboardStatus("Test complete", false, false))
        assertEquals(SpeedDashboardStatus.WARN, dashboardStatus("Test complete — history not saved", false, false))
        assertEquals(SpeedDashboardStatus.INFO, dashboardStatus("Test complete", true, false))
        assertEquals(SpeedDashboardStatus.ERROR, dashboardStatus("Test complete", true, true))
        assertEquals(SpeedDashboardStatus.NEUTRAL, dashboardStatus("Test stopped", false, false))
    }

    @Test fun compactWidthsAndLargeFontsStackWithoutTruncation() {
        assertTrue(useSingleDashboardColumn(279f, 1f))
        assertFalse(useSingleDashboardColumn(280f, 1f))
        assertFalse(useSingleDashboardColumn(600f, 1.29f))
        assertTrue(useSingleDashboardColumn(600f, 1.3f))
        assertTrue(useSingleDashboardColumn(600f, 2f))
    }
}
