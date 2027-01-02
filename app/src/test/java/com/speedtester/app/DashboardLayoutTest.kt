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
    @Test fun detailAndQualityLayoutsPreserveReadableMetricsOnSmallAndLargeFontScreens() {
        assertTrue(detailUseSingleColumn(311f, 1f, 3))
        assertFalse(detailUseSingleColumn(312f, 1f, 3))
        assertTrue(detailUseSingleColumn(600f, 1.3f, 2))
        assertEquals(1, qualityServiceColumns(239f, 1f))
        assertEquals(2, qualityServiceColumns(240f, 1f))
        assertEquals(4, qualityServiceColumns(480f, 1f))
        assertEquals(1, qualityServiceColumns(600f, 1.3f))
        assertTrue(qualityPathAsRows(299f, 1f))
        assertFalse(qualityPathAsRows(300f, 1f))
        assertTrue(qualityPathAsRows(600f, 1.3f))
    }
    @Test fun darkOwnedSurfacesAreNeutralAndLightKeepsOriginalPalette() {
        val root = listOf(File("app/src/main/java/com/speedtester/app"), File("src/main/java/com/speedtester/app")).first { it.isDirectory }
        val rate = File(root, "SpeedRateCards.kt").readText()
        assertTrue(rate.contains("if (light) tint.copy(alpha = 0.07f) else scheme.surfaceContainerHigh"))
        val shortcuts = File(root, "SpeedHomeShortcuts.kt").readText()
        assertTrue(shortcuts.contains("if (light) scheme.primaryContainer else scheme.surfaceContainerHigh"))
        val quality = File(root, "NetworkQualityPage.kt").readText()
        assertTrue(quality.contains("if (light) tint.copy(alpha = .12f) else QualitySurfaceRaised"))
        val map = File(root, "OsmMap.kt").readText()
        assertTrue(map.contains("if (light) MapBackground else scheme.background"))
        assertTrue(map.contains("drawImage(image, dstOffset = dstOffset"))
        val night = listOf(File("app/src/main/res/values-night/themes.xml"), File("src/main/res/values-night/themes.xml")).first { it.isFile }.readText()
        assertTrue(night.contains("android:windowBackground\">@color/n2k02_window_background"))
        assertTrue(night.contains("@color/n2k02_control_accent"))
    }
}
