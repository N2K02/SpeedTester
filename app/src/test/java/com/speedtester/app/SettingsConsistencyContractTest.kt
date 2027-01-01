package com.speedtester.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guard the mRadio-aligned Settings layout. Home and app functionality stay independent. */
class SettingsConsistencyContractTest {
    @Test fun settingsUsesConsistentRowsAndUpdatePlacement() {
        val relative = "app/src/main/java/com/speedtester/app/MainActivity.kt"
        val source = listOf(File(relative), File("../$relative"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $relative")
        val menu = source.substringAfter("3 -> if (!showUpdateDetails) LazyColumn(", "")
        assertTrue("Settings menu section must exist", menu.isNotBlank())
        assertTrue(menu.contains("""N2K02SettingsGroup(title = "Manage your speed tests")"""))
        assertTrue(menu.contains("""N2K02SettingsGroup(title = "App information")"""))
        assertTrue(menu.contains("N2K02SettingsDivider()"))
        assertTrue("Settings must have mRadio-style section heading", menu.contains("Manage your speed tests"))
        assertTrue("Quality must be a primary menu item instead of a Settings submenu",
            !menu.contains("title = \"Network Quality\""))
        assertTrue("Network Quality bottom menu must exist",
            source.contains("label = { Text(\"Quality\") }"))
        assertTrue("Settings should have aligned shared rows", menu.contains("title = \"Test history\""))
        assertTrue("Updates must remain available", menu.contains("title = \"About & updates\""))
        val divider = menu.indexOf("""N2K02SettingsGroup(title = "App information")""")
        val updates = menu.indexOf("title = \"About & updates\"")
        assertTrue("Separate app-information group precedes About & updates", divider >= 0 && updates > divider)
    }
    @Test fun automationAndPermissionsUseGroupedAccessibleControlsWithoutChangingCallbacks() {
        val roots = listOf(File("src/main/java/com/speedtester/app"), File("app/src/main/java/com/speedtester/app"))
        val root = roots.first { it.isDirectory }
        val automation = File(root, "SpeedAutomationScreen.kt").readText()
        val permissions = File(root, "SpeedTesterPermissionsScreen.kt").readText()
        assertTrue(automation.contains("N2K02SettingsGroup("))
        assertTrue(Regex("N2K02SettingsToggleRow").findAll(automation).count() == 4)
        for (callback in listOf("settings.automaticServer = it", "settings.shortOnMetered = it",
            "settings.askOnMetered = it", "settings.testOnOpen = it")) assertTrue(automation.contains(callback))
        assertTrue(permissions.contains("N2K02SettingsRow("))
        assertTrue(permissions.contains("N2K02DashboardStatusChip("))
        assertTrue(permissions.contains("request.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION"))
        assertTrue(permissions.contains("LocalNetworkAccess.exists()"))
        assertTrue(permissions.contains("Settings.ACTION_LOCATION_SOURCE_SETTINGS"))
    }
    @Test fun activityRecreationKeepsCurrentSettingsPageWithoutRetainingPrivateResultPayload() {
        val relative = "app/src/main/java/com/speedtester/app/MainActivity.kt"
        val source = listOf(File(relative), File("../$relative")).first { it.isFile }.readText()
        assertTrue(source.contains("var activeTab by rememberSaveable { mutableIntStateOf(0) }"))
        assertTrue(source.contains("var historyInitialTab by rememberSaveable { mutableIntStateOf(0) }"))
        assertTrue(source.contains("var showUpdateDetails by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(source.contains("var selectedHistory by remember { mutableStateOf<TestResult?>(null) }"))
        assertTrue(source.contains("if (result == null) {\n                        LaunchedEffect(Unit) { activeTab = 1 }"))
    }
    @Test fun qualityPageUsesSharedSurfaceInsteadOfFixedDarkGradient() {
        val root = listOf(File("src/main/java/com/speedtester/app"), File("app/src/main/java/com/speedtester/app")).first { it.isDirectory }
        val quality = File(root, "NetworkQualityPage.kt").readText()
        assertTrue(quality.contains("MaterialTheme.colorScheme.surfaceContainerLow"))
        assertTrue(quality.contains("N2K02DashboardMetricGrid("))
        assertTrue(!quality.contains("Brush.linearGradient("))
        assertTrue(quality.contains("QualityNetworkPathCard(path = path, running = running)"))
        assertTrue(quality.contains("cancelTest() else startTest()"))
    }
}
