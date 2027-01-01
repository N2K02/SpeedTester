package com.speedtester.app

import android.Manifest
import android.content.Context
import android.content.ClipData
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.content.ClipboardManager
import android.provider.Settings
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import dev.n2k02.theme.*
import dev.n2k02.networkcore.MeasurementLease
import androidx.compose.foundation.clickable
import dev.n2k02.updater.hasPendingUpdate
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Socket
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.math.max

private fun Double.finiteOrZero(): Double = if (isFinite()) this else 0.0

private fun formatHistoryDate(raw: String): String {
    return try {
        val parsed = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).parse(raw)
        if (parsed == null) raw else java.text.SimpleDateFormat("dd/MM/yyyy · HH:mm", java.util.Locale.getDefault()).format(parsed)
    } catch (_: Exception) {
        raw
    }
}

data class TestResult(val date: String, val download: Double, val upload: Double, val ping: Long, val jitter: Double, val server: String, val downloadAverage: Double = 0.0, val downloadPeak: Double = 0.0, val uploadAverage: Double = 0.0, val uploadPeak: Double = 0.0, val loadedPing: Long = -1L, val loadedJitter: Double = 0.0, val failedProbes: Int = 0, val probeCount: Int = 0, val networkType: String = "Unknown", val internetAvailable: Boolean = false, val wifiSignal: String = "—", val wifiQuality: String = "—", val wifiLink: String = "—", val wifiFrequency: String = "—", val connectionNote: String = "", val discoveryStatus: String = "Not recorded", val discoveryMs: Long = -1L, val wifiSsid: String = "Unavailable", val wifiBssid: String = "Unavailable", val downloadData: Double = 0.0, val uploadData: Double = 0.0, val dataUsedBytes: Long = 0L)

class MainActivity : ComponentActivity() {
    /** The Quick Settings tile asked for a test that hasn't started yet. */
    private var testWanted by mutableStateOf(false)
    private var admitted by mutableStateOf<Boolean?>(null)
    private var foregroundTicket: AutoCloseable? = null
    private var tileTicket: AutoCloseable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(applicationContext)
        takeTileRequest(intent)
        setContent {
            if (admitted == true) SpeedTesterApp(this, testWanted) {
                testWanted = false
                tileTicket?.close()
                tileTicket = null
            } else if (admitted == false) N2K02Theme { Text(SpeedUpdateAdmission.WAIT_MESSAGE, Modifier.padding(24.dp)) }
        }
    }
    override fun onStart() {
        super.onStart()
        foregroundTicket = SpeedUpdateAdmission.shared.begin("foreground")
        admitted = foregroundTicket != null
    }
    override fun onStop() {
        super.onStop()
        foregroundTicket?.close()
        foregroundTicket = null
    }
    override fun onDestroy() {
        tileTicket?.close()
        tileTicket = null
        foregroundTicket?.close()
        foregroundTicket = null
        super.onDestroy()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeTileRequest(intent)
    }
    private fun takeTileRequest(intent: Intent?) {
        val key = runCatching { intent?.getStringExtra(TestRequest.EXTRA_KEY) }.getOrNull() ?: return
        val admission = SpeedUpdateAdmission.shared.begin("tile-accepted") ?: return
        if (TestRequest.fromTile.take(key, android.os.SystemClock.elapsedRealtime())) {
            SpeedUpdateAdmission.shared.consumeTileRequest()
            tileTicket?.close()
            tileTicket = admission
            testWanted = true
        } else admission.close()
    }
    override fun onResume() {
        super.onResume()
        if (admitted == true) LiveUpdater.onResume(this)
    }

}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SpeedTesterApp(context: Context, testWanted: Boolean, onTestHandled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("speedtester", Context.MODE_PRIVATE) }
    val automation = remember { AutomationSettings(prefs) }
    val history = remember {
        runCatching {
            HistoryJsonCodec.decode(TestHistoryStore.read(context, prefs.getString("history", "[]")))
                .toMutableStateList()
        }.getOrElse { mutableStateListOf() }
    }
    val endpoint = "https://www.speedtest.net/api/js/servers?engine=js&https_functional=true&limit=1000&search=Mauritius"
    var availableServers by remember { mutableStateOf<List<NdtServerCandidate>>(emptyList()) }
    var selectedServer by remember { mutableStateOf<NdtServerCandidate?>(null) }
    var serversLoading by remember { mutableStateOf(false) }
    var lastRefresh by remember { mutableLongStateOf(0L) }
    var serversError by remember { mutableStateOf("") }
    var serverDiscoveryMs by remember { mutableLongStateOf(-1L) }
    var serverDiscoveryStatus by remember { mutableStateOf("Not started") }
    var serverSearch by remember { mutableStateOf("") }
    var serverPage by remember { mutableIntStateOf(0) }
    var distanceOrigin by remember { mutableStateOf(-20.2 to 57.5) }
    var userLocated by remember { mutableStateOf(false) }
    val onDeviceLocation: (Location) -> Unit = { location ->
        distanceOrigin = location.latitude to location.longitude
        userLocated = true
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestDeviceLocation(context, onDeviceLocation)
    }
    // If permission was granted earlier, start locating straight away so the map can open on the user.
    LaunchedEffect(Unit) { requestDeviceLocation(context, onDeviceLocation) }
    var discoveryRound by remember { mutableIntStateOf(0) }
    LaunchedEffect(discoveryRound) {
        val admission = SpeedUpdateAdmission.shared.begin("discovery") ?: run {
            serversError = SpeedUpdateAdmission.WAIT_MESSAGE
            return@LaunchedEffect
        }
        serversLoading = true
        serversError = ""
        serverDiscoveryStatus = "Discovering Mauritius servers…"
        val discoveryStarted = System.nanoTime()
        try {
            availableServers = withContext(Dispatchers.IO) { SpeedEngine.discoverCandidates() }
            lastRefresh = android.os.SystemClock.elapsedRealtime()
            serverDiscoveryMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - discoveryStarted)
            if (availableServers.isEmpty()) {
                serversError = "No HTTPS-compatible Ookla test servers were found in Mauritius. Try Refresh; only country code MU is shown."
                serverDiscoveryStatus = "No compatible servers found"
            } else serverDiscoveryStatus = "Complete · ${availableServers.size} Mauritius servers"
        } catch (e: Exception) {
            serversError = e.message ?: "Unable to discover compatible servers"
            serverDiscoveryMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - discoveryStarted)
            serverDiscoveryStatus = "Failed"
        } finally { serversLoading = false; admission.close() }
    }
    val serversWithDistance = remember(availableServers, distanceOrigin) {
        availableServers.map { candidate ->
            val km = distanceKmBetween(distanceOrigin.first, distanceOrigin.second, candidate.latitude, candidate.longitude)
            candidate.copy(distanceKm = km)
        }
    }
    val selectedServerLive = remember(serversWithDistance, selectedServer) {
        ServerDirectoryLogic.selectedCurrent(serversWithDistance, selectedServer)
    }
    val filteredServers = remember(serversWithDistance, serverSearch) {
        serversWithDistance.filter { candidate ->
            candidate.country.equals("MU", true) &&
            (serverSearch.isBlank() || listOf(candidate.host, candidate.city, candidate.countryName, candidate.label).any { it.contains(serverSearch.trim(), true) })
        }.sortedWith(compareBy<NdtServerCandidate> { it.distanceKm ?: Double.MAX_VALUE }.thenBy { it.latencyMs ?: Long.MAX_VALUE }.thenBy { it.host })
    }
    val serverPageSize = 3
    val serverPageCount = maxOf(1, (filteredServers.size + serverPageSize - 1) / serverPageSize)
    val visibleServers = filteredServers.drop(serverPage * serverPageSize).take(serverPageSize)
    LaunchedEffect(filteredServers.size, serverSearch) { serverPage = 0 }
    // No server to pick by hand each launch: use the one with the best earlier results on this network.
    // A server picked by hand is reused for as long as it is listed.
    LaunchedEffect(availableServers) {
        if (availableServers.isNotEmpty() && (selectedServer == null || availableServers.none { it.serverId == selectedServer?.serverId && it.host == selectedServer?.host })) {
            val savedId = prefs.getString("selected_server_id", null)
            val network = withContext(Dispatchers.IO) { readNetworkInfo(context) }
            selectedServer = (if (automation.automaticServer)
                ServerChoice.automatic(availableServers, history, network.type, network.ssid) else null)
                ?: availableServers.firstOrNull { it.serverId.isNotBlank() && it.serverId == savedId }
                ?: availableServers.first()
        }
    }
    LaunchedEffect(selectedServer?.serverId) {
        selectedServer?.serverId?.takeIf { it.isNotBlank() }?.let { prefs.edit().putString("selected_server_id", it).apply() }
    }
    var testing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready to test") }
    var progress by remember { mutableFloatStateOf(0f) }
    var download by remember { mutableDoubleStateOf(0.0) }
    var upload by remember { mutableDoubleStateOf(0.0) }
    var ping by remember { mutableLongStateOf(-1L) }
    var jitter by remember { mutableDoubleStateOf(0.0) }
    var downloadAverage by remember { mutableDoubleStateOf(0.0) }
    var downloadPeak by remember { mutableDoubleStateOf(0.0) }
    var uploadAverage by remember { mutableDoubleStateOf(0.0) }
    var uploadPeak by remember { mutableDoubleStateOf(0.0) }
    var loadedPing by remember { mutableLongStateOf(-1L) }
    var loadedJitter by remember { mutableDoubleStateOf(0.0) }
    var failedProbes by remember { mutableIntStateOf(0) }
    var probeCount by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    // Preserve navigation through Activity recreation (for example, a font-size change).
    // Selected history details already return to History if the in-memory item is unavailable.
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    // History opens on speed results by default, or quality results when requested.
    var historyInitialTab by rememberSaveable { mutableIntStateOf(0) }
    var showUpdateDetails by rememberSaveable { mutableStateOf(false) }
    val updateStatus by LiveUpdater.controller.status.collectAsState()
    val activityLog = remember { mutableStateListOf("Ready. Start a test to see live diagnostics here.") }
    var netInfo by remember { mutableStateOf(NetworkInfo("Checking…", false, "—", "—", "—", "—", "", "Unavailable", "Unavailable")) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // Poll only on pages displaying live network information, and only while foregrounded.
    // Network Quality uses its own one-shot snapshot and must not incur idle polling.
    LaunchedEffect(lifecycleOwner, activeTab) {
        if (activeTab != 0 && activeTab != 7) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                netInfo = withContext(Dispatchers.IO) { readNetworkInfo(context) }
                kotlinx.coroutines.delay(2500)
            }
        }
    }
    var serverDetails by remember { mutableStateOf(ServerDetails(prefs.getString("server_host", "").orEmpty(), prefs.getString("server_city", "").orEmpty(), prefs.getString("server_country", "").orEmpty(), prefs.getString("server_lat", null)?.toDoubleOrNull(), prefs.getString("server_lon", null)?.toDoubleOrNull())) }
    LaunchedEffect(activeTab, serverDetails.city, serverDetails.country, serverDetails.latitude, serverDetails.longitude) {
        if (activeTab == 2 && serverDetails.latitude == null && serverDetails.longitude == null && serverDetails.city.isNotBlank()) {
            val coords = withContext(Dispatchers.IO) { ServerGeoLocator.locate(serverDetails.city, serverDetails.country) }
            if (coords != null) {
                val mapped = serverDetails.copy(latitude = coords.first, longitude = coords.second)
                serverDetails = mapped
                prefs.edit().putString("server_lat", mapped.latitude.toString()).putString("server_lon", mapped.longitude.toString()).apply()
            }
        }
    }
    var downloadTcp by remember { mutableStateOf<NdtTcpInfo?>(null) }
    var uploadTcp by remember { mutableStateOf<NdtTcpInfo?>(null) }
    var serverIp by remember { mutableStateOf("") }
    var dnsLookupMs by remember { mutableLongStateOf(-1L) }
    var loggedPhase by remember { mutableStateOf("") }
    var gaugeUpload by remember { mutableStateOf(false) }
    var gaugeLiveMbps by remember { mutableFloatStateOf(0f) }
    var liveDownloadMbps by remember { mutableFloatStateOf(0f) }
    var liveUploadMbps by remember { mutableFloatStateOf(0f) }
    // Completed phase rate remains visible while the other direction is measured.
    var downloadPhaseMbps by remember { mutableStateOf<Double?>(null) }
    var uploadPhaseMbps by remember { mutableStateOf<Double?>(null) }
    var showExtendedMetrics by remember { mutableStateOf(false) }
    var showServerPicker by remember { mutableStateOf(false) }
    var livePing by remember { mutableLongStateOf(-1L) }
    var liveJitter by remember { mutableDoubleStateOf(0.0) }
    // All detailed test diagnostics now use the standard opt-in persistent Logs page.
    fun logDiagnostic(message: String) { AppLog.add("SPEED", message) }
    val downloadSamples = remember { mutableStateListOf<Float>() }
    val uploadSamples = remember { mutableStateListOf<Float>() }
    val historyWrites = remember { Mutex() }
    // Serialize edits and publish on main after the durable write completes on IO.
    suspend fun persistHistory(update: (List<TestResult>) -> List<TestResult>): Boolean = historyWrites.withLock {
        val next = update(history.toList())
        val ok = HistoryCommitPolicy.commit(next, { items ->
            withContext(Dispatchers.IO) { TestHistoryStore.write(context, HistoryJsonCodec.encode(items)) }
        }, { items ->
            history.clear()
            history.addAll(items)
        })
        if (!ok) {
            error = "Could not save history. Check device storage."
            logDiagnostic("HISTORY_WRITE_FAILED")
            android.widget.Toast.makeText(context, "Could not save history. Check device storage.", android.widget.Toast.LENGTH_LONG).show()
        }
        ok
    }
    var selectedHistory by remember { mutableStateOf<TestResult?>(null) }
    var runningTest by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var askMobileData by remember { mutableStateOf(false) }
    var arneEndpoint by remember { mutableStateOf<java.net.URI?>(null) }
    var consentTicket by remember { mutableStateOf<AutoCloseable?>(null) }
    var arneTicket by remember { mutableStateOf<AutoCloseable?>(null) }
    DisposableEffect(Unit) {
        onDispose { consentTicket?.close(); arneTicket?.close() }
    }
    val startTest: () -> Unit = start@{
        if (!testing && arneEndpoint == null) {
            val admission = SpeedUpdateAdmission.shared.begin("ordinary") ?: run {
                error = SpeedUpdateAdmission.WAIT_MESSAGE
                return@start
            }
            runningTest = null
            try {
            gaugeLiveMbps = 0f
            gaugeUpload = false; liveDownloadMbps = 0f; liveUploadMbps = 0f; downloadPhaseMbps = null; uploadPhaseMbps = null; testing = true; error = null; progress = 0f; loggedPhase = ""; livePing = -1L; liveJitter = 0.0; downloadAverage = 0.0; downloadPeak = 0.0; uploadAverage = 0.0; uploadPeak = 0.0; loadedPing = -1L; loadedJitter = 0.0; failedProbes = 0; probeCount = 0; downloadSamples.clear(); uploadSamples.clear(); status = "Preparing test…"; activityLog.clear(); activityLog.add("Validating Mauritius Ookla server"); activityLog.add("Preparing HTTPS throughput and latency probes"); activityLog.add("Directory: " + endpoint.trim()); while (activityLog.size > 8) activityLog.removeAt(0)
                                logDiagnostic("========== SPEED TEST START ==========")
            logDiagnostic("Server directory: Speedtest.net public API · country MU")
            logDiagnostic("Network: " + netInfo.type + " | internet=" + netInfo.connected + " | Wi-Fi RSSI=" + netInfo.signal + " | quality=" + netInfo.quality + " | link=" + netInfo.link + " | band=" + netInfo.frequency)
            logDiagnostic("Device clock: " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", java.util.Locale.getDefault()).format(java.util.Date()))
            val chosenServerAtStart = selectedServerLive
            val length = if (automation.shortOnMetered && isMetered(context)) PhaseLength.SHORT else PhaseLength.FULL
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val networkAtStart = connectivity.activeNetwork
            val networkCancellation = NetworkTestCancellation()
            val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    if (network != networkAtStart) networkCancellation.networkChanged()
                }
                override fun onLost(network: android.net.Network) {
                    if (network == networkAtStart) networkCancellation.networkChanged()
                }
            }
            val watchingNetwork = runCatching {
                connectivity.registerDefaultNetworkCallback(networkCallback)
                true
            }.getOrDefault(false)
            val testJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                try {
                    val testNetworkAtStart = withContext(Dispatchers.IO) { readNetworkInfo(context) }
                    var candidate = chosenServerAtStart
                     if (lastRefresh == 0L || android.os.SystemClock.elapsedRealtime() - lastRefresh > 900_000L) {
                         val fresh = runCatching { withContext(Dispatchers.IO) { SpeedEngine.discoverCandidates() } }.getOrNull()
                         if (!fresh.isNullOrEmpty()) {
                             availableServers = fresh
                             lastRefresh = android.os.SystemClock.elapsedRealtime()
                             candidate = fresh.firstOrNull { it.serverId == candidate?.serverId && it.host == candidate?.host }
                                 ?: fresh.firstOrNull { it.latencyMs != null } ?: fresh.first()
                             selectedServer = candidate
                         }
                     }
                     suspend fun measure(serverCandidate: NdtServerCandidate): SpeedOutcome = SpeedEngine.run(endpoint.trim().trimEnd('/'), serverCandidate, length, { server ->
                        scope.launch {
                            serverDetails = server
                            prefs.edit().putString("server_host", server.host).putString("server_city", server.city).putString("server_country", server.country).apply()
                            val coords = withContext(Dispatchers.IO) { ServerGeoLocator.locate(server.city, server.country) }
                            val mapped = server.copy(latitude = coords?.first, longitude = coords?.second)
                            serverDetails = mapped
                            prefs.edit().putString("server_lat", mapped.latitude?.toString()).putString("server_lon", mapped.longitude?.toString()).apply()
                        }
                    }, { phase, value, mbps, needleMbps ->
                        status = phase; progress = value
                        if (phase.contains("Upload", true)) {
                            gaugeUpload = true
                            gaugeLiveMbps = needleMbps ?: 0f
                            liveUploadMbps = mbps.coerceAtLeast(0f)
                        } else if (phase.contains("Download", true)) {
                            gaugeUpload = false
                            gaugeLiveMbps = needleMbps ?: 0f
                            liveDownloadMbps = mbps.coerceAtLeast(0f)
                        }
                        if (loggedPhase != phase) { loggedPhase = phase; activityLog.add(phase + " phase started"); while (activityLog.size > 8) activityLog.removeAt(0) }
                        if (mbps > 0f) { val isUpload = phase.contains("Upload", true); val target = if (isUpload) uploadSamples else downloadSamples; target.add(mbps); if (target.size > 80) target.removeAt(0); if (isUpload) { uploadAverage = target.average(); uploadPeak = (target.maxOrNull() ?: mbps).toDouble() } else { downloadAverage = target.average(); downloadPeak = (target.maxOrNull() ?: mbps).toDouble() }; val line = phase + " live rate: " + String.format(java.util.Locale.US, "%.1f Mbps", mbps); if (activityLog.lastOrNull()?.startsWith(phase + " live rate:") == true) activityLog[activityLog.lastIndex] = line else { activityLog.add(line); if (activityLog.size > 8) activityLog.removeAt(0) } }
                    }, { isUploadPhase, completedMbps ->
                        if (isUploadPhase) {
                            gaugeUpload = true
                            uploadPhaseMbps = completedMbps
                        } else {
                            gaugeUpload = false
                            downloadPhaseMbps = completedMbps
                        }
                        gaugeLiveMbps = completedMbps.toFloat()
                    }, { p, j -> ping = p; jitter = j; livePing = p; liveJitter = j }, { message -> scope.launch { logDiagnostic(message); when { message.startsWith("DISCOVERY TIME:") -> serverDiscoveryMs = message.substringAfter(":").trim().removeSuffix("ms").toLongOrNull() ?: -1L; message.startsWith("DISCOVERY STATUS:") -> serverDiscoveryStatus = message.substringAfter(":").trim() } } })
                    val original = candidate ?: error("No Mauritius server available")
                     val result = try { measure(original) } catch (first: Exception) {
                         if (first is CancellationException) throw first
                         if (networkCancellation.hasChanged() || connectivity.activeNetwork != networkAtStart) throw first
                         logDiagnostic("SERVER_FAILURE " + original.serverId + ": " + first.javaClass.simpleName)
                         status = "Refreshing failed server…"
                         val refreshed = withContext(Dispatchers.IO) { SpeedEngine.discoverCandidates() }
                         if (refreshed.isNotEmpty()) {
                             availableServers = refreshed
                             lastRefresh = android.os.SystemClock.elapsedRealtime()
                         }
                         val alternate = refreshed.firstOrNull { it.host != original.host && it.latencyMs != null }
                             ?: refreshed.firstOrNull { it.host != original.host } ?: throw first
                         downloadSamples.clear(); uploadSamples.clear()
                         downloadAverage = 0.0; downloadPeak = 0.0
                         uploadAverage = 0.0; uploadPeak = 0.0
                         liveDownloadMbps = 0f; liveUploadMbps = 0f
                         gaugeLiveMbps = 0f
                         gaugeUpload = false
                         logDiagnostic("SERVER_FAILOVER " + original.serverId + " -> " + alternate.serverId)
                         candidate = alternate
                         selectedServer = alternate
                         measure(alternate)
                     }
                     download = result.download; upload = result.upload; ping = result.ping; jitter = result.jitter
                    downloadTcp = result.downloadTcp; uploadTcp = result.uploadTcp
                    serverIp = result.serverIp; dnsLookupMs = result.dnsLookupMs
                    downloadAverage = result.downloadAverage; downloadPeak = result.downloadPeak; uploadAverage = result.uploadAverage; uploadPeak = result.uploadPeak
                    loadedPing = result.loadedPing; loadedJitter = result.loadedJitter; failedProbes = result.failedProbes; probeCount = result.probeCount
                    val connectionSnapshot = withContext(Dispatchers.IO) { readNetworkInfo(context) }
                    netInfo = connectionSnapshot
                    val networkChanged = networkCancellation.hasChanged() ||
                        connectivity.activeNetwork != networkAtStart ||
                        NetworkSnapshotPolicy.changed(
                            testNetworkAtStart.type, connectionSnapshot.type,
                            testNetworkAtStart.ssid, connectionSnapshot.ssid,
                            testNetworkAtStart.bssid, connectionSnapshot.bssid
                        )
                    if (networkChanged) {
                        status = "Network changed — test not saved"
                        error = "Connection changed during the test. Retry on a stable network."
                        logDiagnostic("NETWORK_CHANGED_DURING_TEST — discarding mixed-network result")
                        return@launch
                    }
                    val saved = TestResult(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date()), download, upload, ping, jitter, listOf(candidate?.host.orEmpty(), candidate?.city.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { endpoint }, downloadAverage, downloadPeak, uploadAverage, uploadPeak, loadedPing, loadedJitter, failedProbes, probeCount, testNetworkAtStart.type, testNetworkAtStart.connected, testNetworkAtStart.signal, testNetworkAtStart.quality, testNetworkAtStart.link, testNetworkAtStart.frequency, testNetworkAtStart.note, serverDiscoveryStatus, serverDiscoveryMs, testNetworkAtStart.ssid, testNetworkAtStart.bssid, result.downloadData, result.uploadData, result.dataUsedBytes)
                    if (!persistHistory { (listOf(saved) + it).take(100) }) {
                        status = "Test complete — history not saved"
                        return@launch
                    }
 logDiagnostic("RESULT download=" + "%.2f".format(java.util.Locale.US, download) + " Mbps, upload=" + "%.2f".format(java.util.Locale.US, upload) + " Mbps, idlePing=" + ping + " ms, jitter=" + "%.2f".format(java.util.Locale.US, jitter) + " ms"); logDiagnostic("Stability: loadedPing=" + loadedPing + " ms, loadedJitter=" + "%.2f".format(java.util.Locale.US, loadedJitter) + " ms, failedProbes=" + failedProbes + "/" + probeCount); logDiagnostic("========== SPEED TEST SUCCESS =========="); status = "Test complete"; activityLog.add("Test completed successfully"); activityLog.add("Download: " + String.format(java.util.Locale.US, "%.1f Mbps", download) + " · Upload: " + String.format(java.util.Locale.US, "%.1f Mbps", upload)); activityLog.add("Loaded TCP ping: " + (if (loadedPing >= 0) "$loadedPing ms" else "unavailable") + " · failed probes $failedProbes/$probeCount"); while (activityLog.size > 8) activityLog.removeAt(0)
                } catch (e: CancellationException) {
                    if (networkCancellation.hasChanged()) {
                        status = "Network changed — test cancelled"
                        error = "Connection changed during the test. Retry on a stable network."
                        gaugeLiveMbps = 0f
                        logDiagnostic("NETWORK_CHANGED_DURING_TEST — transfer cancelled")
                    } else {
                        status = "Test stopped"
                    }
                    throw e
                } catch (e: Exception) { if (serverDiscoveryStatus == "Discovering…") serverDiscoveryStatus = "Failed"; logDiagnostic("FATAL " + e.javaClass.name + ": " + (e.message ?: "Test failed")); e.cause?.let { logDiagnostic("CAUSE " + it.javaClass.name + ": " + (it.message ?: "no message")) }; e.stackTrace.take(8).forEach { logDiagnostic("  at " + it.toString()) }; error = e.message ?: "Test failed"; status = "Test failed"; activityLog.add("ERROR: " + (e.message ?: "Test failed")); while (activityLog.size > 8) activityLog.removeAt(0) }
                finally {
                    if (watchingNetwork) runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
                    testing = false
                    progress = 1f
                }
            }
            runningTest = testJob
            testJob.invokeOnCompletion {
                if (watchingNetwork) runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
                admission.close()
            }
            networkCancellation.attach(testJob)
            // Check after registration too, in case the default network changed immediately.
            if (connectivity.activeNetwork != networkAtStart) networkCancellation.networkChanged()
            } catch (failure: Exception) {
                // If launch was reached, completion owns the ticket; don't
                // release it ahead of actual cancellation/teardown.
                val active = runningTest?.takeIf { it.isActive }
                if (active != null) active.cancel() else { testing = false; admission.close() }
                error = "Unable to start speed test"
            }
        }
    }
    val askOrStart: () -> Unit = {
        if (arneEndpoint == null) {
            if (automation.askOnMetered && isMetered(context)) {
                if (consentTicket == null) consentTicket = SpeedUpdateAdmission.shared.begin("mobile-consent")
                if (consentTicket != null) askMobileData = true else error = SpeedUpdateAdmission.WAIT_MESSAGE
            } else { startTest() }
        }
    }
    // A dark screen slows the radio down and would spoil the measurement.
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(testing) {
        view.keepScreenOn = testing
        onDispose { view.keepScreenOn = false }
    }
    var openedTest by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(selectedServerLive != null) {
        if (selectedServerLive != null && !openedTest) {
            val admission = SpeedUpdateAdmission.shared.begin("test-on-open") ?: return@LaunchedEffect
            try {
                openedTest = true
                val onWifi = withContext(Dispatchers.IO) { readNetworkInfo(context).type } == "Wi-Fi"
                if (automation.testOnOpen && onWifi && !isMetered(context)) startTest()
            } finally { admission.close() }
        }
    }
    // From the Quick Settings tile: same path as the Start button, so mobile data is still asked about.
    var searchedAgain by remember { mutableStateOf(false) }
    LaunchedEffect(testWanted, selectedServerLive != null, serversLoading, serversError) {
        if (!testWanted) return@LaunchedEffect
        activeTab = 0
        showUpdateDetails = false
        selectedHistory = null
        when (TileStart.next(testing, selectedServerLive != null, !serversLoading && serversError.isNotEmpty(), searchedAgain)) {
            TileStart.START -> { openedTest = true; searchedAgain = false; askOrStart(); onTestHandled() }
            TileStart.SEARCH_AGAIN -> { searchedAgain = true; discoveryRound++ }
            TileStart.GIVE_UP -> { searchedAgain = false; onTestHandled() }
            TileStart.WAIT -> Unit
        }
    }
    BackHandler(enabled = activeTab == 10) { activeTab = 0 }
    BackHandler(enabled = activeTab == 11) { activeTab = 3 }
    BackHandler(enabled = activeTab == 8) { selectedHistory = null; activeTab = 1 }
    BackHandler(enabled = activeTab == 5 || activeTab == 6 || activeTab == 7) { activeTab = 0 }
    BackHandler(enabled = activeTab == 9) { activeTab = 3 }
    BackHandler(enabled = activeTab == 3 && showUpdateDetails) { showUpdateDetails = false }
    BackHandler(enabled = activeTab == 1 || activeTab == 2) { activeTab = 3 }
    N2K02Theme { N2K02DashboardTheme {
        val activeBackground = MaterialTheme.colorScheme.background
        androidx.compose.runtime.SideEffect {
            (context as? ComponentActivity)?.window?.let { window ->
                val color = activeBackground.toArgb()
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(color))
                window.decorView.setBackgroundColor(color)
                @Suppress("DEPRECATION")
                window.navigationBarColor = color
                if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = activeBackground.luminance() > .5f
                    isAppearanceLightNavigationBars = activeBackground.luminance() > .5f
                }
            }
        }
        arneEndpoint?.let { endpoint ->
            ArneLinkTestDialog(context, endpoint, lifecycleOwner.lifecycle,
                onDismiss = { arneEndpoint = null; arneTicket?.close(); arneTicket = null }, onLog = { message -> logDiagnostic(message) })
        }
        if (askMobileData) MobileDataQuestion(
            estimateMb = DataUse.estimateMb(history, netInfo.type, automation.shortOnMetered),
            start = { askAgain ->
                askMobileData = false; automation.askOnMetered = askAgain; startTest()
                consentTicket?.close(); consentTicket = null
            },
            cancel = { askMobileData = false; consentTicket?.close(); consentTicket = null },
        )
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                when {
                                    activeTab == 10 -> Icons.Default.NetworkCheck
                                    activeTab == 8 -> Icons.Default.History
                                    activeTab == 7 -> Icons.Default.NetworkCheck
                                    activeTab == 6 -> Icons.Default.Bolt
                                    activeTab == 5 -> Icons.Default.Wifi
                                    activeTab == 9 -> Icons.Default.LocationOn
                                    activeTab == 11 -> Icons.Default.AutoAwesome
                                    activeTab == 3 && showUpdateDetails -> Icons.Default.Update
                                    activeTab == 3 -> Icons.Default.Settings
                                    activeTab == 2 -> Icons.Default.Timeline
                                    activeTab == 1 -> Icons.Default.History
                                    else -> Icons.Default.NetworkCheck
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                            )
                            Text(when {
                                activeTab == 10 -> "Network Quality"
                                activeTab == 8 -> "Test result"
                                activeTab == 7 -> "Network Info"
                                activeTab == 6 -> "Test Servers"
                                activeTab == 5 -> "Wi-Fi Analyser"
                                activeTab == 9 -> "Permissions"
                                activeTab == 11 -> "Automation"
                                activeTab == 3 && showUpdateDetails -> "About & updates"
                                activeTab == 3 -> "Settings"
                                activeTab == 2 -> "Server"
                                activeTab == 1 -> "History"
                                else -> "Home"
                            }, fontWeight = FontWeight.SemiBold)
                        }
                    },
                    actions = {
                        dev.n2k02.updater.N2K02AppIcon(Modifier.size(28.dp))
                        Text("SpeedTester", modifier = Modifier.padding(start = 6.dp, end = 12.dp),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
            bottomBar = {
                Column {
                    // Always in reach, also on small screens where the page itself scrolls.
                    if (activeTab == 0) Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        if (testing) OutlinedButton(
                            onClick = {
                                logDiagnostic("SPEED_TEST_STOPPED")
                                runningTest?.cancel()
                            },
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                        ) {
                            Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp))
                            Text("STOP TEST", fontWeight = FontWeight.Bold)
                        } else Button(
                            onClick = askOrStart, enabled = selectedServerLive != null,
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp))
                            Text(if (selectedServerLive == null) "FINDING A SERVER…" else "START TEST", fontWeight = FontWeight.Bold)
                        }
                        // Keep this row visible but disabled during ordinary tests: the
                        // Start and Stop buttons must stay at exactly the same position.
                        TextButton(
                            onClick = {
                                if (!testing) selectedServerLive?.let { server ->
                                    runCatching { SpeedEngine.arneEndpoint(server) }
                                        .onSuccess {
                                            if (arneTicket == null) arneTicket = SpeedUpdateAdmission.shared.begin("arne-consent")
                                            if (arneTicket != null) arneEndpoint = it else error = SpeedUpdateAdmission.WAIT_MESSAGE
                                        }
                                        .onFailure { error = "Selected ARNE test endpoint unavailable" }
                                }
                            },
                            enabled = !testing && arneEndpoint == null && selectedServerLive != null && MeasurementLease.available,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (MeasurementLease.available) "ARNE link comparison" else "ARNE unavailable") }
                    }
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        NavigationBarItem(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0; showUpdateDetails = false },
                            icon = { Icon(Icons.Default.Speed, contentDescription = "Speed test") },
                            label = { Text("Speed") },
                        )
                        NavigationBarItem(
                            selected = activeTab == 10,
                            onClick = { activeTab = 10; showUpdateDetails = false },
                            icon = { Icon(Icons.Default.Timeline, contentDescription = "Network Quality") },
                            label = { Text("Quality") },
                            alwaysShowLabel = true,
                        )
                        NavigationBarItem(
                            selected = activeTab == 5,
                            onClick = { activeTab = 5; showUpdateDetails = false },
                            icon = { Icon(Icons.Default.Wifi, contentDescription = "Wi-Fi Analyser") },
                            label = { Text("Wi-Fi") },
                            alwaysShowLabel = true,
                        )
                        NavigationBarItem(
                            selected = activeTab != 0 && activeTab != 10 && activeTab != 5,
                            onClick = { activeTab = 3; showUpdateDetails = false },
                            icon = { dev.n2k02.updater.N2K02UpdateBadgedIcon(updateStatus) { Icon(Icons.Default.Settings, "Settings") } },
                            label = { Text("Settings") },
                        )
                        NavigationBarItem(
                            selected = false,
                            onClick = {
                                // Preserve an explicit cancellation event before stopping work.
                                if (testing) logDiagnostic("SPEED_TEST_CANCELLED_BY_QUIT")
                                scope.cancel()
                                LiveUpdater.controller.cancel()
                                (context as? ComponentActivity)?.finishAndRemoveTask()
                            },
                            icon = { Icon(Icons.Default.PowerSettingsNew, contentDescription = "Quit") },
                            label = { Text("Quit") },
                            alwaysShowLabel = true,
                        )
                    }
                }
            }, containerColor = MaterialTheme.colorScheme.background
        ) { padding ->
            when (activeTab) {
                10 -> NetworkQualityPage(
                    context = context,
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
                5 -> WifiAnalyzerScreen(context, modifier = Modifier.fillMaxSize().padding(padding))
                11 -> SpeedAutomationScreen(automation, modifier = Modifier.fillMaxSize().padding(padding))
                9 -> SpeedTesterPermissionsScreen(context, modifier = Modifier.fillMaxSize().padding(padding))
                0 -> LazyColumn(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp)
                ) {
                    item {
                        Card(onClick = { activeTab = 6 },
                            shape = RoundedCornerShape(24.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.fillMaxWidth().padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                N2K02DashboardSectionHeader(
                                    title = "Test Server",
                                    icon = Icons.Default.Bolt,
                                    subtitle = selectedServerLive?.let { it.sponsor.ifBlank { "Ookla" } + " · " + it.city }
                                        ?: "Finding Mauritius server…",
                                    status = "Change ›", statusTone = N2K02DashboardTone.INFO, compact = true,
                                )
                                Text("Mauritius · #" + (selectedServerLive?.serverId ?: "—") + " · HTTPS",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(selectedServerLive?.distanceKm?.let { "%.1f km".format(java.util.Locale.US, it) }
                                        ?: "Distance —", style = MaterialTheme.typography.bodySmall)
                                    Text(selectedServerLive?.latencyMs?.let { "$it ms TCP" }
                                        ?: "Ping —", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                                HorizontalDivider()
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Wifi, null, tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(19.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(if (netInfo.type == "Wi-Fi") "Wi-Fi · " + netInfo.ssid else netInfo.type,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        if (netInfo.type == "Wi-Fi") {
                                            Text("BSSID: " + netInfo.bssid,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1)
                                            if (netInfo.ssid == "Unavailable" || netInfo.bssid == "Unavailable") {
                                                TextButton(onClick = { activeTab = 9 }) {
                                                    Text("Manage Wi-Fi permissions")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        N2K02DashboardPanel(Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                N2K02DashboardStatusChip(
                                    status,
                                    when (dashboardStatus(status, testing, error != null)) {
                                        SpeedDashboardStatus.GOOD -> N2K02DashboardTone.GOOD
                                        SpeedDashboardStatus.INFO -> N2K02DashboardTone.INFO
                                        SpeedDashboardStatus.WARN -> N2K02DashboardTone.WARN
                                        SpeedDashboardStatus.ERROR -> N2K02DashboardTone.ERROR
                                        SpeedDashboardStatus.NEUTRAL -> N2K02DashboardTone.NEUTRAL
                                    },
                                )
                                val lastFinished = history.firstOrNull()
                                SpeedRateCards(
                                    download = SpeedRatePresentation.shown(
                                        testing, downloadPhaseMbps, liveDownloadMbps,
                                        lastFinished?.download
                                    ),
                                    upload = SpeedRatePresentation.shown(
                                        testing, uploadPhaseMbps, liveUploadMbps,
                                        lastFinished?.upload
                                    )
                                )
                                val gauge = SpeedometerDisplay.select(
                                    testing = testing,
                                    liveIsUpload = gaugeUpload,
                                    liveReadoutMbps = if (gaugeUpload) liveUploadMbps else liveDownloadMbps,
                                    liveNeedleMbps = gaugeLiveMbps
                                )
                                SpeedometerDial(
                                    speedMbps = gauge.readoutMbps,
                                    isUpload = gauge.isUpload,
                                    needleSpeedMbps = gauge.needleMbps
                                )
                                if (testing && gaugeUpload) {
                                    Text(
                                        "Needle: outgoing transfer estimate · Live rate: server-confirmed uploads",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                val shownPing = if (testing && livePing >= 0) livePing
                                    else if (ping >= 0) ping else history.firstOrNull()?.ping ?: -1
                                N2K02DashboardMetricGrid(listOf(
                                    N2K02DashboardMetricItem("TCP ping", if (shownPing >= 0) "$shownPing ms" else "—"),
                                    N2K02DashboardMetricItem("Jitter", "%.1f ms".format(java.util.Locale.US,
                                        if (testing) liveJitter else history.firstOrNull()?.jitter ?: jitter)),
                                    N2K02DashboardMetricItem("Failed probes", if (probeCount > 0) "$failedProbes/$probeCount"
                                        else history.firstOrNull()?.let { "${it.failedProbes}/${it.probeCount}" } ?: "—"),
                                ), preferredColumns = 3, compact = true)
                                if (testing) { Spacer(Modifier.height(8.dp)); LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) }
                                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    if (!testing && history.isNotEmpty()) item {
                        SpeedInsightCard(remember(history.toList()) { SpeedInsight.explain(history.first(), history.drop(1)) })
                    }
                    item {
                        val previous = history.firstOrNull()
                        val details = HomeMetricsSnapshot(
                            download = if (testing) liveDownloadMbps.toDouble()
                                else previous?.download ?: download.takeIf { it > 0.0 },
                            upload = if (testing) liveUploadMbps.toDouble()
                                else previous?.upload ?: upload.takeIf { it > 0.0 },
                            downloadAverage = if (testing) downloadAverage
                                else previous?.downloadAverage,
                            downloadPeak = if (testing) downloadPeak else previous?.downloadPeak,
                            uploadAverage = if (testing) uploadAverage else previous?.uploadAverage,
                            uploadPeak = if (testing) uploadPeak else previous?.uploadPeak,
                            downloadData = if (testing) null else previous?.downloadData?.takeIf { it > 0.0 },
                            uploadData = if (testing) null else previous?.uploadData?.takeIf { it > 0.0 },
                            loadedPing = if (testing) loadedPing else previous?.loadedPing ?: loadedPing,
                            loadedJitter = if (testing) loadedJitter else previous?.loadedJitter,
                            network = netInfo.type,
                            ssid = netInfo.ssid,
                            bssid = netInfo.bssid,
                            connected = netInfo.connected,
                            signal = netInfo.signal,
                            quality = netInfo.quality,
                            linkSpeed = netInfo.link,
                            frequency = netInfo.frequency,
                            serverName = selectedServerLive?.sponsor?.ifBlank { "Ookla server" }
                                ?: "No test server selected",
                            serverHost = selectedServerLive?.host.orEmpty(),
                            serverLocation = selectedServerLive?.city?.ifBlank { "Mauritius" }
                                ?: "Mauritius"
                        )
                        HomeDetailedMetrics(
                            expanded = showExtendedMetrics,
                            onToggle = { showExtendedMetrics = !showExtendedMetrics },
                            metrics = details
                        )
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HomeShortcut(Icons.Default.Wifi, "Wi-Fi Analyser", "Nearby networks",
                                MaterialTheme.colorScheme.primary, { activeTab = 5 }, Modifier.weight(1f))
                            HomeShortcut(Icons.Default.History, "Results", "Test history",
                                MaterialTheme.colorScheme.primary, { activeTab = 1 }, Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HomeShortcut(Icons.Default.Bolt, "Test Servers", "Mauritius servers",
                                MaterialTheme.colorScheme.primary, { activeTab = 6 }, Modifier.weight(1f))
                            HomeShortcut(Icons.Default.NetworkCheck, "Network Info", "SSID and details",
                                MaterialTheme.colorScheme.primary, { activeTab = 7 }, Modifier.weight(1f))
                        }
                    }
                }
                1 -> SpeedTestHistoryTabbedScreen(
                    context = context,
                    initialPage = historyInitialTab,
                    history = history,
                    modifier = Modifier.fillMaxSize().padding(padding),
                    export = {

                        val csv = SpeedHistoryCsv.export(history)
                                val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }; val file = File(exportDir, "speedtester-history.csv"); file.writeText(csv)
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export history"))
                            
                    },
                    clear = {
                        scope.launch { persistHistory { emptyList() } }
                    },
                    open = { result -> selectedHistory = result; activeTab = 8 }
                )
                8 -> {
                    val result = selectedHistory
                    if (result == null) {
                        LaunchedEffect(Unit) { activeTab = 1 }
                    } else {
                        SpeedTestResultDetails(
                            result = result,
                            findings = SpeedInsight.explain(result, history.drop(history.indexOf(result) + 1)),
                            modifier = Modifier.fillMaxSize().padding(padding),
                            back = { selectedHistory = null; activeTab = 1 },
                            share = { shareTestResult(context, result) },
                            delete = {
                                scope.launch {
                                    val deleted = persistHistory { it.toMutableList().apply { remove(result) } }
                                    if (deleted && activeTab == 8 && selectedHistory == result) {
                                        selectedHistory = null
                                        activeTab = 1
                                    }
                                }
                            }
                        )
                    }
                }
                6 -> SpeedServerDirectory(
                    servers = serversWithDistance,
                    selected = selectedServerLive,
                    loading = serversLoading,
                    error = serversError,
                    modifier = Modifier.fillMaxSize().padding(padding),
                    onSelect = { candidate ->
                        if (!testing) { automation.automaticServer = false; selectedServer = candidate; activeTab = 0 }
                    },
                    onRefresh = {

                                        scope.launch {
                                            serversLoading = true; serversError = ""; serverDiscoveryStatus = "Refreshing Mauritius server directory…"
                                            val discoveryStarted = System.nanoTime()
                                            try {
                                                val refreshed = withContext(Dispatchers.IO) { SpeedEngine.discoverCandidates() }
                                                availableServers = refreshed
                                                serverDiscoveryMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - discoveryStarted)
                                                if (refreshed.isEmpty()) {
                                                    serversError = "No HTTPS-compatible Ookla servers were found in Mauritius. The directory may not currently list a local server."
                                                    serverDiscoveryStatus = "No compatible servers found"
                                                } else serverDiscoveryStatus = "Complete · ${refreshed.size} Mauritius servers"
                                                if (refreshed.isNotEmpty() && refreshed.none { it.serverId == selectedServer?.serverId && it.host == selectedServer?.host }) selectedServer = refreshed.firstOrNull { it.latencyMs != null } ?: refreshed.first()
                                            } catch (e: Exception) {
                                                serversError = e.message ?: "Server refresh failed"
                                                serverDiscoveryMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - discoveryStarted)
                                                serverDiscoveryStatus = "Failed"
                                            } finally { serversLoading = false }
                                        }
                                    
                    }
                )
                7 -> LazyColumn(Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp),
                    contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Card(colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Current Connection", style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold)
                                InfoRow("Network", netInfo.type)
                                if (netInfo.type == "Wi-Fi") {
                                    InfoRow("Wi-Fi name (SSID)", netInfo.ssid)
                                    InfoRow("Access point (BSSID)", netInfo.bssid)
                                    InfoRow("Wi-Fi signal", netInfo.signal)
                                    InfoRow("Signal quality", netInfo.quality)
                                    InfoRow("Wi-Fi link speed (router)", netInfo.link)
                                    Text("Wi-Fi link speed is not internet download speed. Test results measure throughput to the selected server.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    InfoRow("Frequency / band", netInfo.frequency)
                                    if (netInfo.ssid == "Unavailable") {
                                        Text("To display the network name, Android needs precise Location permission and enabled Location services.",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = { activeTab = 9 }) {
                                            Text("Open Permissions")
                                        }
                                    }
                                }
                                InfoRow("Validated Internet",
                                    if (netInfo.connected) "Available" else "Unavailable")
                                InfoRow("Connection note", netInfo.note)
                                 if (netInfo.type == "Mobile data") {
                                     Text("Exact LTE/5G and signal details may require Android phone permissions or carrier access.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                 }
                            }
                        }
                    }
                }
                2 -> LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text("Server map", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                    if (serversLoading || serverDiscoveryMs < 0L || availableServers.isEmpty()) {
                        item {
                            Card(shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (serversLoading || serverDiscoveryMs < 0L) CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    Text(
                                        when {
                                            serversLoading || serverDiscoveryMs < 0L -> "Server map is disabled until discovery finishes."
                                            else -> "No Mauritius servers are available to plot. Refresh discovery on the Test page."
                                        },
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            Card(shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Mauritius test servers", fontWeight = FontWeight.Bold)
                                    Text("${serversWithDistance.count { it.latitude != null && it.longitude != null }} of  ${serversWithDistance.size} servers have map coordinates. Tap a marker for provider, city, distance and ping.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                    val mapped = serversWithDistance.filter { it.latitude != null && it.longitude != null }
                                    if (mapped.isNotEmpty()) {
                                        ServerMapView(mapped, distanceOrigin.first, distanceOrigin.second, Modifier.fillMaxWidth().height(420.dp), userLocated = userLocated, onMapLog = { message ->
                                            val stamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault()).format(java.util.Date())
                                            activityLog.add("MAP $stamp · $message")
                                            while (activityLog.size > 8) activityLog.removeAt(0)
                                            logDiagnostic("MAP $message")
                                        })
                                        Text("Server locations are approximate directory coordinates, not exact equipment addresses. © OpenStreetMap contributors.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                                    } else {
                                        Box(Modifier.fillMaxWidth().height(180.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(14.dp)).padding(18.dp), contentAlignment = Alignment.Center) {
                                            Text("The discovered server directory did not provide coordinates for these servers.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Card(shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Servers · nearest first", fontWeight = FontWeight.Bold)
                                    serversWithDistance.forEachIndexed { index, server ->
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                            Column(Modifier.weight(1f)) {
                                                Text(server.label, fontWeight = FontWeight.SemiBold)
                                                Text(server.city.ifBlank { server.host }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                            }
                                            Text(server.distanceKm?.let { "%.1f km".format(java.util.Locale.US, it) } ?: "— km", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                        }
                                        if (index < serversWithDistance.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                3 -> if (!showUpdateDetails) LazyColumn(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                ) {
                    item {
                        N2K02SettingsGroup(title = "Manage your speed tests") {
                            N2K02SettingsRow(title = "Automation", icon = Icons.Default.AutoAwesome,
                                subtitle = "Server choice, mobile data and tests that start by themselves",
                                onClick = { activeTab = 11; showUpdateDetails = false })
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                N2K02SettingsDivider()
                                N2K02SettingsRow(title = "Quick Settings tile", icon = Icons.Default.Speed,
                                    subtitle = "Add a tile that opens the app and starts a test",
                                    onClick = { TestTileService.requestAdd(context) })
                            }
                            N2K02SettingsDivider()
                            N2K02SettingsRow(title = "Permissions", icon = Icons.Default.LocationOn,
                                subtitle = "Wi-Fi scanning, precise location and Android access",
                                onClick = { activeTab = 9; showUpdateDetails = false })
                            N2K02SettingsDivider()
                            N2K02SettingsRow(title = "Test history", icon = Icons.Default.History,
                                subtitle = "Previous speed tests and CSV export",
                                onClick = { historyInitialTab = 0; activeTab = 1 })
                            N2K02SettingsDivider()
                            N2K02SettingsRow(title = "Server map", icon = Icons.Default.Bolt,
                                subtitle = "Discovered Mauritius speed-test servers",
                                onClick = {
                                    if (!serversLoading && serverDiscoveryMs >= 0L) {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                                            requestDeviceLocation(context, onDeviceLocation)
                                        } else locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    }
                                    activeTab = 2
                                })
                        }
                    }
                    item {
                        N2K02SettingsGroup(title = "App information") {
                            N2K02SettingsRow(title = "About & updates", icon = Icons.Default.Update,
                                subtitle = if (updateStatus.hasPendingUpdate()) "A new update is available" else "Version and update checks",
                                trailing = { dev.n2k02.updater.N2K02UpdateBadge(updateStatus) },
                                onClick = { showUpdateDetails = true })
                        }
                    }
                } else LazyColumn(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                ) {
                    item {
                        val experimental by LiveUpdater.experimentalEnabled.collectAsState()
                        dev.n2k02.updater.N2K02UpdateScreen(
                            controller = LiveUpdater.controller,
                            installGuard = LiveUpdater.installGuard,
                            experimentalEnabled = experimental,
                            onExperimentalEnabledChange = LiveUpdater::setExperimentalEnabled,
                        )
                    }
                }

            }
        }
    } }
}


@Composable
private fun UpdateSectionCard(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            content()
        }
    }
}

@Composable private fun Metric(label: String, value: String, unit: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall); Text(value, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge); Text(unit, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
}
@Composable
private fun InfoRow(label: String, value: String) {
    val verbose = value.length > 25 || label.length > 23 || LocalDensity.current.fontScale >= 1.3f
    if (verbose) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold)
        }
    }
}
@Composable private fun StatTile(label: String, value: String, unit: String, tint: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            Text(value, color = tint, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            Text(unit, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
    }
}
private fun shareTestResult(context: Context, item: TestResult) {
    val shareText = buildString {
        append("SpeedTester result · ").append(item.date).append("\n")
        append("Download: %.1f Mbps (avg %.1f, peak %.1f, data %.1f)\n".format(item.download, item.downloadAverage, item.downloadPeak, item.downloadData))
        append("Upload: %.1f Mbps (avg %.1f, peak %.1f, data %.1f)\n".format(item.upload, item.uploadAverage, item.uploadPeak, item.uploadData))
        append("Idle TCP latency: ").append(item.ping).append(" ms · jitter %.1f ms\n".format(item.jitter))
        append("Loaded TCP latency: ").append(if (item.loadedPing >= 0) "${item.loadedPing} ms" else "unavailable").append(" · jitter %.1f ms\n".format(item.loadedJitter))
        append("Connection probes failed: ").append(item.failedProbes).append("/").append(item.probeCount).append("\n")
        append("Server: ").append(item.server)
    }
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText), "Share speed test result"))
}
/** Mobile data, and Wi-Fi that Android was told to treat as limited, such as a phone hotspot. */
private fun isMetered(context: Context): Boolean =
    (context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered

private data class NetworkInfo(val type: String, val connected: Boolean, val signal: String, val quality: String, val link: String, val frequency: String, val note: String, val ssid: String, val bssid: String)
@Suppress("DEPRECATION")
private fun readNetworkInfo(context: Context): NetworkInfo {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
    // Prefer the active network's WifiInfo on modern Android; fall back for older releases.
    val transportInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        caps?.transportInfo as? android.net.wifi.WifiInfo
    } else null
    val info = transportInfo ?: runCatching { wifi.connectionInfo }.getOrNull()
    val wifiAssociated = runCatching { wifi.connectionInfo?.networkId ?: -1 }.getOrDefault(-1) >= 0
    val validated = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    val captivePortal = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
    val cell = context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager
    val carrier = runCatching { cell.networkOperatorName }.getOrDefault("").ifBlank { "Unknown carrier" }
    val cellularSignal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching { cell.signalStrength?.level?.let { "Signal level $it/4" } ?: "Signal unavailable" }.getOrDefault("Signal restricted by Android")
    } else "Signal unavailable on this Android version"
    val cellularType = runCatching {
        when (cell.dataNetworkType) {
            android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> "LTE (4G)"
            android.telephony.TelephonyManager.NETWORK_TYPE_NR -> "NR (5G)"
            android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP -> "HSPA+"
            android.telephony.TelephonyManager.NETWORK_TYPE_UMTS -> "UMTS (3G)"
            android.telephony.TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE (2G)"
            else -> "Unknown technology"
        }
    }.getOrDefault("Restricted by Android")
    val type = when {
        caps == null -> "Disconnected"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Other"
    }
    val isWifi = type == "Wi-Fi"
    val freq = if (isWifi && info != null && info.frequency > 0) (if (info.frequency >= 5925) "6 GHz" else if (info.frequency >= 4900) "5 GHz" else "2.4 GHz") + " (" + info.frequency + " MHz)" else "—"
    val hasWifiInfo = isWifi && info?.rssi?.let { it in -126..0 } == true
    val rssi = if (hasWifiInfo) info!!.rssi else 0
    val quality = when { !hasWifiInfo -> "Unavailable"; rssi >= -50 -> "Excellent"; rssi >= -60 -> "Very good"; rssi >= -67 -> "Good"; rssi >= -75 -> "Fair"; else -> "Weak" }
    val note = when {
        captivePortal -> "Guest Wi-Fi sign-in required (captive portal)"
        !validated && caps != null -> "Internet not validated: guest sign-in, DNS, or network restrictions"
        type == "Mobile data" -> "$carrier · $cellularType · $cellularSignal" + if (wifiAssociated) " · Wi-Fi associated; cellular is the active route" else ""
        !isWifi -> "Wi-Fi is not the active network"
        !hasWifiInfo -> "Android is restricting Wi-Fi signal details; link speed and band may still be available"
        else -> "Signal is refreshed every 2.5 seconds; RSSI is an Android-reported estimate"
    }
    val allowedName = (isWifi || wifiAssociated) &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        runCatching {
            LocationManagerCompat.isLocationEnabled(context.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        }.getOrDefault(false)
    val direct = if (allowedName) runCatching { wifi.connectionInfo }.getOrNull() else null
    val rawName = if (allowedName) listOf(info?.ssid, direct?.ssid)
        .mapNotNull { it?.trim('"') }
        .firstOrNull { it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true) }
        .orEmpty() else ""
    val ssid = rawName.takeIf { it.isNotBlank() && !it.equals("<unknown ssid>", true) } ?: "Unavailable"
    val rawBssid = if (allowedName) listOf(info?.bssid, direct?.bssid)
        .firstOrNull { !it.isNullOrBlank() &&
            it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" }.orEmpty() else ""
    val bssid = rawBssid.takeIf {
        it.isNotBlank() && it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00"
    } ?: "Unavailable"
    return NetworkInfo(type, validated, if (hasWifiInfo) "$rssi dBm" else "—", quality, if (isWifi && info != null && info.linkSpeed > 0) info.linkSpeed.toString() + " Mbps" else "—", freq, note, ssid, bssid)
}
private data class ServerDetails(val host: String, val city: String, val country: String, val latitude: Double? = null, val longitude: Double? = null) {
    val location: String get() = listOf(city, country).filter { it.isNotBlank() && it != "null" }.joinToString(", ")
}
private object ServerGeoLocator {
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()
    fun locate(city: String, country: String): Pair<Double, Double>? {
        if (city.isBlank()) return null
        val queries = listOf("$city, $country", city).filter { it.isNotBlank() }.distinct()
        for ((index, text) in queries.withIndex()) {
            if (index > 0) Thread.sleep(1100L)
            val found = runCatching {
                val query = java.net.URLEncoder.encode(text, "UTF-8")
                val request = Request.Builder()
                    .url("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=$query")
                    .header("User-Agent", "SpeedTester-Android/1.0 (server map)")
                    .header("Accept", "application/json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val results = org.json.JSONArray(response.body?.string() ?: "[]")
                    if (results.length() == 0) return@use null
                    val item = results.getJSONObject(0)
                    val lat = item.optString("lat").toDoubleOrNull() ?: return@use null
                    val lon = item.optString("lon").toDoubleOrNull() ?: return@use null
                    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) null else lat to lon
                }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }
}
@Composable private fun TcpInfoRows(info: NdtTcpInfo?) {
    if (info == null || listOf(info.minRttUs, info.rttUs, info.rttVarUs, info.bytesRetrans, info.busyTimeUs, info.receiverLimitedUs, info.senderLimitedUs).all { it == null }) {
        Text("Server did not provide TCP_INFO samples for this direction.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        return
    }
    InfoRow("Server minimum RTT", info.minRttUs?.let { "%.2f ms".format(java.util.Locale.US, it / 1000.0) } ?: "—")
    InfoRow("Server smoothed RTT", info.rttUs?.let { "%.2f ms".format(java.util.Locale.US, it / 1000.0) } ?: "—")
    InfoRow("RTT variation", info.rttVarUs?.let { "%.2f ms".format(java.util.Locale.US, it / 1000.0) } ?: "—")
    InfoRow("TCP retransmitted bytes", info.bytesRetrans?.toString() ?: "—")
    InfoRow("Retransmission ratio", info.retransmissionPercent?.let { "%.3f%% (rough indicator)".format(java.util.Locale.US, it) } ?: "—")
    InfoRow("Sender busy time", info.busyTimeUs?.let { "%.1f s".format(java.util.Locale.US, it / 1_000_000.0) } ?: "—")
    InfoRow("Receiver-window limited", info.receiverLimitedUs?.let { "%.1f s".format(java.util.Locale.US, it / 1_000_000.0) } ?: "—")
    InfoRow("Sender-buffer limited", info.senderLimitedUs?.let { "%.1f s".format(java.util.Locale.US, it / 1_000_000.0) } ?: "—")
}
private const val USER_LOCATION_ZOOM = 11.0

/**
 * Server map drawn natively in Compose (see OsmMap.kt). Controls are Compose overlays; the camera is
 * re-framed only when the server data or distance origin changes, not on every recomposition.
 */
@Composable
private fun ServerMapView(
    servers: List<NdtServerCandidate>,
    originLat: Double,
    originLon: Double,
    modifier: Modifier = Modifier,
    userLocated: Boolean = false,
    onMapLog: (String) -> Unit = {}
) {
    val density = LocalDensity.current
    val tileSize = mapTileSizePx(density.density)
    val framePadding = with(density) { 56.dp.toPx() }
    var tileSource by remember { mutableStateOf(MapTileSources.Standard) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val camera = remember { MapCameraState(originLat, originLon, 8.0) }

    val markers = remember(servers, originLat, originLon, userLocated) {
        buildList {
            add(
                if (userLocated) MapMarker("origin", originLat, originLon, "Your location", "Approximate device location, used for server distances", isOrigin = true)
                else MapMarker("origin", originLat, originLon, "Distance reference", "Your location is unavailable, so distances use central Mauritius", isOrigin = true)
            )
            servers.forEachIndexed { index, server ->
                val lat = server.latitude
                val lon = server.longitude
                if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                    val distance = server.distanceKm?.let { String.format(java.util.Locale.US, "%.1f km away", it) } ?: "Distance unavailable"
                    val ping = server.latencyMs?.let { "$it ms TCP ping" } ?: "TCP ping unavailable"
                    add(MapMarker(server.serverId.ifBlank { server.host + "#" + index }, lat, lon, server.label, "${server.city}\n$distance · $ping\n${server.host}"))
                }
            }
        }
    }
    val serverPoints = remember(markers) { markers.filter { !it.isOrigin }.map { it.latitude to it.longitude } }

    // Start on the user's location when it is known; otherwise frame every server pin.
    // Keyed on a ~1 km rounded position so small location refinements don't yank the map around.
    val originKey = if (userLocated) "%.2f,%.2f".format(java.util.Locale.US, originLat, originLon) else "unlocated"
    val mapReady = viewSize.width > 0 && viewSize.height > 0
    LaunchedEffect(originKey, mapReady, if (userLocated) Unit else markers) {
        if (!mapReady) return@LaunchedEffect
        if (userLocated) {
            camera.moveTo(originLat, originLon, USER_LOCATION_ZOOM)
            onMapLog("Map centred on your location; zoom=$USER_LOCATION_ZOOM")
        } else {
            camera.fit(markers.map { it.latitude to it.longitude }, viewSize.width, viewSize.height, framePadding, tileSize)
            onMapLog("Location unavailable; map framed on all servers; zoom=${"%.1f".format(java.util.Locale.US, camera.zoom)}")
        }
    }

    // Explain pin counts: servers in the same city share one coordinate and are drawn as one numbered pin.
    LaunchedEffect(servers) {
        val located = servers.filter { it.latitude != null && it.longitude != null }
        val distinct = located.map { "%.4f,%.4f".format(java.util.Locale.US, it.latitude, it.longitude) }.distinct().size
        onMapLog("Servers on map=${located.size}; distinct pin locations=$distinct; without coordinates=${servers.size - located.size}")
        located.forEach { onMapLog("Server ${it.serverId.ifBlank { it.host }} ${it.sponsor.ifBlank { it.host }} · ${it.city} @ ${it.latitude},${it.longitude}") }
    }

    Box(modifier = modifier) {
        OsmTileMap(
            markers = markers,
            source = tileSource,
            camera = camera,
            modifier = Modifier.fillMaxSize().onSizeChanged { viewSize = it },
            reloadToken = reloadToken,
            onMapLog = onMapLog
        )

        Row(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MapTileSources.all.forEach { source ->
                TextButton(
                    onClick = {
                        if (tileSource != source) {
                            tileSource = source
                            onMapLog("Tile style changed to ${source.name}")
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(source.name, color = if (tileSource == source) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            TextButton(
                onClick = {
                    reloadToken++
                    onMapLog("Manual reload requested; source=${tileSource.name}")
                },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text("Reload", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
        }

        Column(
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val center = Offset(viewSize.width / 2f, viewSize.height / 2f)
            TextButton(onClick = { camera.zoomAround(center, viewSize.width, viewSize.height, tileSize, kotlin.math.floor(camera.zoom) + 1.0) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                Text("+", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
            }
            TextButton(onClick = { camera.zoomAround(center, viewSize.width, viewSize.height, tileSize, kotlin.math.ceil(camera.zoom) - 1.0) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                Text("−", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
            }
            TextButton(onClick = { camera.moveTo(originLat, originLon, if (userLocated) USER_LOCATION_ZOOM else 9.0) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Text("Here", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = {
                if (serverPoints.isNotEmpty()) camera.fit(serverPoints, viewSize.width, viewSize.height, framePadding, tileSize)
            }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                Text("Fit", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private data class NdtTcpInfo(
    val minRttUs: Long? = null, val rttUs: Long? = null, val rttVarUs: Long? = null,
    val bytesRetrans: Long? = null, val bytesSent: Long? = null, val bytesAcked: Long? = null,
    val busyTimeUs: Long? = null, val receiverLimitedUs: Long? = null, val senderLimitedUs: Long? = null
) {
    val retransmissionPercent: Double? get() = if ((bytesSent ?: 0L) > 0L && bytesRetrans != null) bytesRetrans!!.toDouble() * 100.0 / bytesSent!! else null
}
private data class SpeedOutcome(val download: Double, val upload: Double, val ping: Long, val jitter: Double, val downloadAverage: Double, val downloadPeak: Double, val uploadAverage: Double, val uploadPeak: Double, val loadedPing: Long, val loadedJitter: Double, val failedProbes: Int, val probeCount: Int, val downloadTcp: NdtTcpInfo?, val uploadTcp: NdtTcpInfo?, val serverIp: String, val dnsLookupMs: Long, val downloadData: Double = 0.0, val uploadData: Double = 0.0, val dataUsedBytes: Long = 0L)
private data class NdtMeasurement(val mbps: Double, val averageMbps: Double, val peakMbps: Double, val bytes: Long, val elapsedSeconds: Double, val tcpInfo: NdtTcpInfo?)
internal data class NdtServerCandidate(
    val host: String, val city: String, val country: String, val countryName: String,
    val downloadUrl: String, val uploadUrl: String,
    val latitude: Double? = null, val longitude: Double? = null,
    val distanceKm: Double? = null, val latencyMs: Long? = null,
    val serverId: String = "", val sponsor: String = ""
) {
    val label: String get() = (sponsor.ifBlank { "Ookla server" }) + " · " + city.ifBlank { host } + (if (serverId.isNotBlank()) " (#$serverId)" else "")
}
private fun distanceKmBetween(originLat: Double, originLon: Double, lat: Double?, lon: Double?): Double? {
    if (lat == null || lon == null) return null
    val targetLat = Math.toRadians(lat); val targetLon = Math.toRadians(lon)
    val startLat = Math.toRadians(originLat); val startLon = Math.toRadians(originLon)
    val dLat = targetLat - startLat; val dLon = targetLon - startLon
    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) + kotlin.math.cos(startLat) * kotlin.math.cos(targetLat) * kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
    return 6371.0 * 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
}
private fun getLastKnownLocation(context: Context): Location? {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    // Do not use an arbitrary provider's first cached fix: it may be hours old.
    val nowNanos = android.os.SystemClock.elapsedRealtimeNanos()
    return listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
        .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        .filter { LocationFixPolicy.isFresh(it.elapsedRealtimeNanos, nowNanos) }
        .maxByOrNull { it.elapsedRealtimeNanos }
}
/**
 * Reports the device location: the last known fix immediately (if any), then a fresh fix from the
 * fused or network provider when it arrives. Needs only coarse location; does nothing without permission.
 */
private fun requestDeviceLocation(context: Context, onLocation: (Location) -> Unit) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
    getLastKnownLocation(context)?.let(onLocation)
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
    val provider = when {
        android.os.Build.VERSION.SDK_INT >= 31 && runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false) -> LocationManager.FUSED_PROVIDER
        runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
        else -> return
    }
    runCatching {
        LocationManagerCompat.getCurrentLocation(
            manager, provider, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(context)
        ) { location -> if (location != null) onLocation(location) }
    }
}
private object SpeedEngine {
    private const val SERVERS_URL = "https://www.speedtest.net/api/js/servers?engine=js&https_functional=true&limit=1000"
    /** Parallel connections start at [StreamScaling.INITIAL] and scale up to [StreamScaling.MAX] while throughput still climbs. */
    private const val STREAMS = StreamScaling.INITIAL
    /** The first part of each phase is TCP ramp-up; the headline speed is measured after it and after stream scaling settles. */
    private const val WARMUP_MS = 2000L
    private val discoveryClient = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        // No overall call timeout: transfers are stopped by the test clock, not by OkHttp.
        .retryOnConnectionFailure(false)
        // Room for every scaled stream to keep its own keep-alive connection.
        .connectionPool(okhttp3.ConnectionPool(StreamScaling.MAX + 2, 1, TimeUnit.MINUTES))
        // HTTP/1.1 keeps each stream on its own TCP connection (HTTP/2 would share one).
        .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        .build()

    private fun transferUri(server: NdtServerCandidate): java.net.URI {
        val raw = java.net.URI(server.uploadUrl)
        val host = server.serverId.takeIf { it.matches(Regex("\\d+")) }
            ?.let { "server-$it.prod.hosts.ooklaserver.net" }
            ?: raw.host ?: error("The selected Ookla server URL is invalid")
        return java.net.URI(raw.scheme, raw.userInfo, host, raw.port, raw.path, raw.query, raw.fragment)
    }

    fun arneEndpoint(server: NdtServerCandidate): java.net.URI = transferUri(server)

    suspend fun discoverCandidates(): List<NdtServerCandidate> = withContext(Dispatchers.IO) {
        // Search terms improve coverage, but the local country-code check is authoritative.
        val searches = listOf("Mauritius", "my.t", "Mauritius Telecom", "Emtel", "CHiLi", "4342", "18685", "30612")
        // All searches run at once instead of one after another.
        val pages = kotlinx.coroutines.coroutineScope {
            searches.map { term ->
                async {
                    runCatching {
                        val url = SERVERS_URL + "&search=" + java.net.URLEncoder.encode(term, "UTF-8")
                        discoveryClient.newCall(Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", "SpeedTester-Android/1.0").build()).execute().use { response ->
                            if (!response.isSuccessful) "[]" else response.body?.string() ?: "[]"
                        }
                    }.getOrDefault("[]")
                }
            }.awaitAll()
        }
        val found = linkedMapOf<String, NdtServerCandidate>()
        for (jsonText in pages) {
            val json = runCatching { JSONArray(jsonText) }.getOrNull() ?: continue
            for (i in 0 until json.length()) {
                val item = json.optJSONObject(i) ?: continue
                val country = item.optString("cc").uppercase(java.util.Locale.ROOT)
                if (country != "MU") continue
                if (item.optInt("https_functional", 0) != 1) continue
                val rawUrl = item.optString("url")
                if (rawUrl.isBlank()) continue
                val secureUrl = runCatching {
                    val u = java.net.URI(rawUrl)
                    if (u.host.isNullOrBlank()) "" else java.net.URI("https", u.userInfo, u.host, u.port, u.path, u.query, u.fragment).toString()
                }.getOrDefault("")
                if (!secureUrl.startsWith("https://")) continue
                val parsed = runCatching { java.net.URI(secureUrl) }.getOrNull() ?: continue
                val hostPort = item.optString("host").ifBlank { parsed.rawAuthority.orEmpty() }
                val id = item.optString("id")
                val key = id.ifBlank { hostPort }
                if (found.containsKey(key)) continue
                val city = item.optString("name").takeUnless { it == "null" }.orEmpty()
                val sponsor = item.optString("sponsor").takeUnless { it == "null" }.orEmpty()
                val lat = item.optString("lat").toDoubleOrNull()
                val lon = item.optString("lon").toDoubleOrNull()
                found[key] = NdtServerCandidate(
                    hostPort, city, country, "Mauritius", secureUrl, secureUrl,
                    lat, lon, distanceKmBetween(-20.2, 57.5, lat, lon), null, id, sponsor
                )
            }
        }
        // Latency to every server, measured in parallel too.
        val measured = kotlinx.coroutines.coroutineScope {
            // Bound concurrent TCP probes to avoid socket bursts on older phones and mobile networks.
            val probeSlots = kotlinx.coroutines.sync.Semaphore(8)
            found.values.map { candidate ->
                async {
                    probeSlots.withPermit {
                    val latency = runCatching {
                        val uri = transferUri(candidate)
                        val address = java.net.InetSocketAddress(uri.host, if (uri.port > 0) uri.port else 443)
                        val probes = mutableListOf<Long>()
                        repeat(3) {
                            runCatching {
                                val started = System.nanoTime()
                                Socket().use { it.connect(address, 900) }
                                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                            }.getOrNull()?.let { probes.add(it) }
                        }
                        MeasurementReliability.discoveryPingMs(probes)
                    }.getOrNull()
                    candidate.copy(latencyMs = latency)
                    }
                }
            }.awaitAll()
        }
        measured.filter { it.country == "MU" }
            .sortedWith(compareBy<NdtServerCandidate> { it.latencyMs ?: Long.MAX_VALUE }.thenBy { it.distanceKm ?: Double.MAX_VALUE }.thenBy { it.sponsor })
            .take(30)
    }

    /** Result of one direction: headline (after ramp-up), whole-phase average, peak, bytes and seconds. */
    private data class Phase(val mbps: Double, val averageMbps: Double, val peakMbps: Double, val bytes: Long, val seconds: Double, val latency: MeasurementReliability.Latency, val failedProbes: Int, val attemptedProbes: Int, val dataMbps: Double) {
        val loadedPing: Long get() = latency.mean
        val loadedJitter: Double get() = latency.jitter
    }

    /**
     * Runs [STREAMS] transfers in parallel for [length], reporting the combined rate about every
     * 250 ms. [transfer] performs one cancellable request, returning false for a handled size probe.
     * Only successful requests count toward worker health; uploads also track server-accepted bytes.
     */
    private suspend fun runPhase(
        label: String, length: PhaseLength, from: Float, to: Float, probeAddress: java.net.InetSocketAddress, verifyUpload: Boolean,
        onUpdate: (String, Float, Float, Float?) -> Unit, onLog: (String) -> Unit,
        transfer: (
            transfers: PhaseTransfers,
            moved: java.util.concurrent.atomic.AtomicLong,
            acknowledged: java.util.concurrent.atomic.AtomicLong,
            uploadSizing: UploadRequestSizing,
            remainingNanos: Long,
        ) -> Boolean,
    ): Phase = kotlinx.coroutines.coroutineScope {
        val transfers = PhaseTransfers()
        val sent = java.util.concurrent.atomic.AtomicLong()
        val acknowledged = java.util.concurrent.atomic.AtomicLong()
        val failures = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val probeFailures = java.util.concurrent.atomic.AtomicInteger()
        val probeAttempts = java.util.concurrent.atomic.AtomicInteger()
        val latency = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val workers = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()
        val start = System.nanoTime()
        val duration = TimeUnit.SECONDS.toNanos(length.maximumSeconds)
        val minimumDuration = TimeUnit.SECONDS.toNanos(length.minimumSeconds)
        val phaseDeadline = java.util.concurrent.atomic.AtomicLong(start + minimumDuration)
        val errors = java.util.concurrent.atomic.AtomicInteger()
        val successfulRequests = java.util.concurrent.atomic.AtomicLong()
        var launched = 0
        var targetStreams = STREAMS
        val maxLaunches = StreamScaling.MAX + 4
        // Share only the explicit server HTTP 413 ceiling, not per-worker timing.
        // New or replacement workers won't repeat a known rejected body size.
        val uploadPhaseCeiling = UploadPhaseCeiling()
        fun launchWorker(n: Int) = workers.add(launch(Dispatchers.IO) {
                var retries = 0
                val uploadSizing = UploadRequestSizing(uploadPhaseCeiling)
                while (!transfers.stopped) {
                    try {
                        if (!transfer(transfers, sent, acknowledged, uploadSizing, phaseDeadline.get() - System.nanoTime())) continue
                        if (!transfers.stopped) successfulRequests.incrementAndGet()
                        retries = 0
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (transfers.stopped) break
                        errors.incrementAndGet()
                        failures.compareAndSet(null, e)
                        onLog(label + " stream " + n + ": " + e.javaClass.simpleName)
                        if (++retries >= 3) break
                        kotlinx.coroutines.delay(300)
                    }
                }
            })
        fun addWorkers(count: Int) {
            repeat(count) { launchWorker(++launched) }
        }
        addWorkers(STREAMS)
        val probeWorker = launch(Dispatchers.IO) {
            // Sample loaded latency across the whole phase, not only the ramp-up.
            while (!transfers.stopped) {
                kotlinx.coroutines.delay(350)
                if (transfers.stopped) return@launch
                val socket = Socket()
                transfers.run(cancel = { runCatching { socket.close() } }) {
                    probeAttempts.incrementAndGet()
                    try {
                        val started = System.nanoTime()
                        socket.connect(probeAddress, 1100)
                        if (!transfers.stopped) latency.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (!transfers.stopped) probeFailures.incrementAndGet()
                    } finally {
                        runCatching { socket.close() }
                    }
                }
                kotlinx.coroutines.delay(400)
            }
        }
        try {
            val gaugeRate = GaugeTransferRate(start)
            val confirmedRate = GaugeTransferRate(start, 1_500_000_000L)
            var lastAt = start
            var lastBytes = 0L
            var lastMovedBytes = 0L
            var unacknowledgedIntervals = 0
            var longestSampleNanos = 0L
            var warmupBytes = -1L
            var warmupAt = 0L
            var scalingSettled = false
            var lastCheckAt = start
            var lastCheckMoved = 0L
            var plateauIntervals = 0
            var extended = false
            var previousCheckMbps: Double? = null
            val windowPoints = mutableListOf<ThroughputReport.Point>()
            while (System.nanoTime() - start < duration) {
                kotlinx.coroutines.delay(250)
                val now = System.nanoTime()
                val movedBytes = sent.get()
                val total = TransferAccounting.countableBytes(movedBytes, acknowledged.get(), verifyUpload)
                val needleMbps = gaugeRate.sample(now, movedBytes)
                val liveMbps = confirmedRate.sample(now, total)
                if (verifyUpload && total == lastBytes && movedBytes > lastMovedBytes) unacknowledgedIntervals++
                longestSampleNanos = maxOf(longestSampleNanos, now - lastAt)
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - start)
                if (!scalingSettled && now - lastCheckAt >= TimeUnit.MILLISECONDS.toNanos(StreamScaling.CHECK_INTERVAL_MS)) {
                    // Bytes moved (not lumpy upload acknowledgements) show whether more streams help.
                    val checkMbps = (movedBytes - lastCheckMoved).coerceAtLeast(0L) * 8_000.0 / (now - lastCheckAt)
                    workers.removeAll { it.isCompleted }
                    val plan = StreamScaling.plan(targetStreams, elapsedMs, previousCheckMbps, checkMbps,
                        verifyUpload, workers.size, launched, maxLaunches, plateauIntervals)
                    if (previousCheckMbps == null) onLog("$label adaptive ramp engine: " + if (plan.usedRust) "rust" else "kotlin")
                    targetStreams += plan.added
                    val replacements = plan.replacements
                    addWorkers(replacements)
                    plateauIntervals = plan.plateau
                    if (replacements > 0) {
                        onLog("$label: ${workers.size}/$targetStreams active streams, total launched=$launched, exploration rate=" +
                            "%.1f".format(java.util.Locale.US, checkMbps) + " Mbps")
                    } else if (plan.settled) {
                        scalingSettled = true
                        onLog("$label: settled at ${workers.size}/$targetStreams active connections after $elapsedMs ms")
                    }
                    if (checkMbps > 0.0) previousCheckMbps = checkMbps
                    lastCheckAt = now
                    lastCheckMoved = movedBytes
                }
                if (warmupBytes < 0 && StreamScaling.warmupReached(elapsedMs, scalingSettled, WARMUP_MS,
                        TimeUnit.SECONDS.toMillis(length.minimumSeconds), length.minimumMeasureMs)) {
                    warmupBytes = total
                    warmupAt = now
                }
                if (warmupBytes >= 0L) windowPoints.add(ThroughputReport.Point(now, total))
                val fraction = ((now - start).toDouble() / duration).toFloat().coerceIn(0f, 1f)
                onUpdate(label, from + (to - from) * fraction, ThroughputReport.payloadRate(liveMbps.toDouble()).toFloat(),
                    ThroughputReport.payloadRate(needleMbps.toDouble()).toFloat())
                lastAt = now
                lastBytes = total
                lastMovedBytes = movedBytes
                // If every stream exhausted retries, a partial phase is not a valid speed test.
                if ((workers.isEmpty() || MeasurementReliability.allWorkersFailed(
                        workers.count { it.isCompleted }, workers.size, transfers.stopped
                    )) && (scalingSettled || elapsedMs >= StreamScaling.SCALING_DEADLINE_MS || launched >= maxLaunches)) {
                    error("$label: all transfer streams failed before the test finished; " +
                        (failures.get()?.message ?: "retry on another server"))
                }
                if (now - start >= minimumDuration) {
                    if (ThroughputReport.stable(windowPoints)) break
                    if (!extended) {
                        extended = true
                        phaseDeadline.set(start + duration)
                        onLog("$label: unstable throughput, extending measurement to ${length.maximumSeconds} s")
                    }
                }
            }
            // Freeze the final sampled bytes and time together before cancellation/cleanup.
            val end = lastAt
            val total = lastBytes
            val failedWorkers = (targetStreams - workers.count { !it.isCompleted }).coerceAtLeast(0)
            transfers.stop()
            workers.forEach { it.cancel() }
            probeWorker.cancelAndJoin()
            workers.forEach { it.join() }
            onLog("$label gauge: longest sample gap ${TimeUnit.NANOSECONDS.toMillis(longestSampleNanos)} ms, " +
                "$unacknowledgedIntervals intervals with upload traffic awaiting acknowledgment")
            if (longestSampleNanos > TimeUnit.MILLISECONDS.toNanos(750)) {
                onLog("$label warning: speed samples delayed; the gauge may briefly lag on a busy device")
            }
            if (verifyUpload && unacknowledgedIntervals >= 3) {
                onLog("$label note: outgoing traffic is waiting for server confirmation; live needle is an estimate")
            }
            if (total <= 0L) error(label + ": no server-accepted data; " +
                (failures.get()?.javaClass?.simpleName ?: "no successful transfer"))
            val seconds = ((end - start) / 1_000_000_000.0).coerceAtLeast(.001)
            val average = total * 8.0 / seconds / 1_000_000.0
            // Include the entire sampled measurement interval in both directions, including stalls.
            val steady = if (warmupBytes >= 0L && end > warmupAt)
                ThroughputReport.measuredMbps(total - warmupBytes, end - warmupAt)
                else average
            if (steady <= 0.0) error("$label: no confirmed throughput after warmup")
            if (failedWorkers * 2 >= targetStreams) error("$label: too many transfer streams failed")
            onLog("$label requests: completed=${successfulRequests.get()}, errors=${errors.get()}, missing workers=$failedWorkers/$targetStreams, launched=$launched, measured bytes=$total")
            if (failedWorkers > 0 || errors.get() > 0) onLog("$label warning: some transfer requests failed")
            val report = ThroughputReport.summarize(windowPoints)
            onLog("$label throughput window engine: " + if (report.usedRust) "rust" else "kotlin")
            if (!report.stable) onLog("$label warning: throughput remained variable")
            val samples = synchronized(latency) { latency.toList() }
            onLog(label + " concurrent loaded latency probes: " + samples.size + "/" + probeAttempts.get())
            if (samples.isEmpty()) onLog("$label warning: loaded latency unavailable; no successful TCP probes")
            // Trimmed rates are useful diagnostics, but do not discard slow intervals from the headline.
            val trimmed = report.trimmedMbps ?: steady
            val headline = ThroughputReport.payloadRate(steady)
            onLog(label + " result: data throughput " + "%.2f".format(java.util.Locale.US, steady) +
                " Mbps, trimmed " + "%.2f".format(java.util.Locale.US, trimmed) +
                " Mbps, measured headline " +
                "%.2f".format(java.util.Locale.US, headline) + " Mbps")
            val latencyMetrics = MeasurementReliability.latency(samples)
            onLog("$label latency session engine: " + if (latencyMetrics.usedRust) "rust" else "kotlin")
            onLog("$label gauge engine: " + if (confirmedRate.usedRust) "rust" else "kotlin")
            Phase(headline, ThroughputReport.payloadRate(average), ThroughputReport.payloadRate(maxOf(report.sustainedPeak, steady)), total, seconds,
                latencyMetrics, probeFailures.get(), probeAttempts.get(), steady)
        } finally {
            transfers.stop()
            workers.forEach { it.cancel() }
            probeWorker.cancel()
        }
    }

    suspend fun run(base: String, selectedServer: NdtServerCandidate?, length: PhaseLength, onServer: (ServerDetails) -> Unit, onUpdate: (String, Float, Float, Float?) -> Unit, onPhaseFinished: (Boolean, Double) -> Unit, onMetrics: (Long, Double) -> Unit, onLog: (String) -> Unit): SpeedOutcome = withContext(Dispatchers.IO) {
        val publishProgress: (String, Float, Float, Float?) -> Unit = { phase, progress, rate, needleRate ->
            // Drawing or input work on main should not delay the transfer sampling clock.
            launch(Dispatchers.Main.immediate) { onUpdate(phase, progress, rate, needleRate) }
        }
        val server = selectedServer ?: error("Select a Mauritius Ookla-compatible server first")
        // Discovery and transfer use the same certificate-valid hostname and port.
        val uploadUri = transferUri(server)
        val uploadEndpoint = uploadUri.toString()
        val host = uploadUri.host ?: error("The selected Ookla server URL is invalid")
        val port = if (uploadUri.port > 0) uploadUri.port else 443
        val locationName = listOf(server.sponsor, server.city, server.countryName).filter { it.isNotBlank() }.joinToString(" · ")
        onLog("Engine: Ookla-compatible HTTPS transfer test, " + StreamScaling.INITIAL + "-" + StreamScaling.MAX + " adaptive parallel connections per direction, " + length.minimumSeconds + "-" + length.maximumSeconds + " s per phase; measured payload Mbps")
        onLog("Discovery: Speedtest.net public server directory")
        onLog("Country filter: MU (enforced locally)")
        onLog("Selected server ID: " + server.serverId)
        onLog("Sponsor: " + server.sponsor)
        onLog("Server endpoint (certificate-valid Ookla hostname): " + uploadEndpoint)
        onLog("TLS: normal certificate and hostname verification enabled; no bypass")
        onServer(ServerDetails(server.host, server.city, server.country, server.latitude, server.longitude))

        val dnsStart = System.nanoTime()
        val resolved = runCatching { InetAddress.getAllByName(host).firstOrNull() }.getOrNull()
        val resolvedAddress = resolved?.hostAddress.orEmpty()
        val dnsLookupMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - dnsStart)
        onLog("DNS lookup: " + (resolvedAddress.ifBlank { "failed" }) + " in " + dnsLookupMs + "ms")
        val probeAddress = if (resolved != null) java.net.InetSocketAddress(resolved, port)
            else java.net.InetSocketAddress(host, port)
        val pings = mutableListOf<Long>()
        repeat(8) { index ->
            val started = System.nanoTime()
            val result = runCatching {
                Socket().use { it.connect(probeAddress, 1500) }
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            }
            result.onSuccess { pings.add(it) }
                .onFailure { onLog("TCP latency probe " + (index + 1) + "/8 failed: " + it.javaClass.simpleName) }
            result.getOrNull()?.let { onLog("TCP latency probe " + (index + 1) + "/8: " + it + "ms") }
            val liveLatency = MeasurementReliability.latency(pings)
            onMetrics(liveLatency.mean, liveLatency.jitter)
            publishProgress("Measuring latency", .02f + .06f * (index + 1) / 8f, 0f, null)
            kotlinx.coroutines.delay(100)
        }
        val idle = MeasurementReliability.latency(pings)
        val ping = idle.mean
        val jitter = idle.jitter
        if (pings.isEmpty()) onLog("Idle TCP latency unavailable; HTTPS throughput test continues")

        // Ookla classic servers expose random-size JPEG payloads beside upload.php. Each stream
        // requests it again whenever it finishes, until the time is up.
        val downloadBase = java.net.URI(uploadEndpoint).let { u -> u.path.substringBeforeLast("/", "") + "/random4000x4000.jpg" }
        onLog("Download endpoint: " + java.net.URI(uploadUri.scheme, null, uploadUri.host, uploadUri.port, downloadBase, null, null))
        publishProgress("Downloading · Ookla server", .08f, 0f, null)
        val down = runPhase("Downloading · Ookla server", length, .08f, .50f, probeAddress, false, publishProgress, onLog) { transfers, counter, _, _, _ ->
            val url = java.net.URI(uploadUri.scheme, uploadUri.userInfo, uploadUri.host, uploadUri.port, downloadBase, "nocache=" + System.nanoTime(), null).toString()
            val call = client.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").header("User-Agent", "SpeedTester-Android/1.0").build())
            transfers.run(cancel = call::cancel) {
                call.execute().use { response ->
                    if (!response.isSuccessful) error("Ookla download endpoint returned HTTP " + response.code + ". This server may not support the compatible transfer endpoint.")
                    val body = response.body ?: error("Ookla download endpoint returned an empty response")
                    if (!TransferTuning.validDownloadType(response.header("Content-Type")) || body.contentLength() == 0L)
                        error("Unexpected download payload; select another compatible server")
                    body.byteStream().use { input ->
                        val buffer = ByteArray(128 * 1024)
                        var requestBytes = 0L
                        while (!transfers.stopped) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            requestBytes += count
                            counter.addAndGet(count.toLong())
                        }
                        if (!transfers.stopped && requestBytes == 0L) error("Empty download payload")
                    }
                }
            }
            true
        }
        launch(Dispatchers.Main.immediate) { onPhaseFinished(false, down.mbps) }
        onLog("DOWNLOAD: bytes=${down.bytes}, elapsed=" + "%.2f".format(java.util.Locale.US, down.seconds) + "s, after ramp-up=" + "%.2f".format(java.util.Locale.US, down.mbps) + " Mbps, whole phase=" + "%.2f".format(java.util.Locale.US, down.averageMbps) + " Mbps")

        publishProgress("Uploading · Ookla server", .55f, 0f, null)
        val payload = ByteArray(TransferTuning.MAX_UPLOAD_BYTES).also { java.security.SecureRandom().nextBytes(it) }
        val up = runPhase("Uploading · Ookla server", length, .55f, .95f, probeAddress, true, publishProgress, onLog) { transfers, counter, accepted, sizing, remainingNanos ->
            val nonce = java.util.UUID.randomUUID().toString()
            val requestUrl = java.net.URI(uploadUri.scheme, uploadUri.userInfo, uploadUri.host, uploadUri.port, uploadUri.path, "nocache=$nonce", null).toString()
            val requestBytes = sizing.requestBytes(remainingNanos)
            val requestStart = System.nanoTime()
            val body = object : okhttp3.RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = requestBytes.toLong()
                override fun writeTo(sink: okio.BufferedSink) {
                    var offset = 0
                    while (offset < requestBytes) {
                        if (transfers.stopped) throw java.io.IOException("Test time is up")
                        // Complete Okio segments are emitted by write without flushing each chunk.
                        val n = minOf(16 * 1024, requestBytes - offset)
                        sink.write(payload, offset, n)
                        counter.addAndGet(n.toLong())
                        offset += n
                    }
                }
            }
            val call = client.newCall(Request.Builder().url(requestUrl).post(body).header("Cache-Control", "no-cache").header("User-Agent", "SpeedTester-Android/1.0").build())
            var requestAccepted = false
            transfers.run(cancel = call::cancel) {
                call.execute().use { response ->
                    requestAccepted = sizing.onResponse(response.code, requestBytes, System.nanoTime() - requestStart)
                    if (requestAccepted) {
                        accepted.addAndGet(requestBytes.toLong())
                    } else {
                        onLog("Upload endpoint rejected $requestBytes bytes (HTTP 413); retrying with a smaller request")
                    }
                }
            }
            requestAccepted
        }
        launch(Dispatchers.Main.immediate) { onPhaseFinished(true, up.mbps) }
        onLog("UPLOAD: bytes=${up.bytes}, elapsed=" + "%.2f".format(java.util.Locale.US, up.seconds) + "s, after ramp-up=" + "%.2f".format(java.util.Locale.US, up.mbps) + " Mbps, whole phase=" + "%.2f".format(java.util.Locale.US, up.averageMbps) + " Mbps")

        publishProgress("Checking connection stability", .96f, 0f, null)
        val loadedPing = TransferAccounting.loadedPing(down.loadedPing, up.loadedPing)
        val loadedJitter = TransferAccounting.loadedJitter(down.loadedJitter, up.loadedJitter)
        val failed = down.failedProbes + up.failedProbes
        val totalProbes = down.attemptedProbes + up.attemptedProbes
        onLog("Concurrent loaded TCP latency: download=" + down.loadedPing + " ms, upload=" +
            up.loadedPing + " ms; combined worst=" + loadedPing + " ms")
        onLog("Ookla-compatible server: " + server.host + " (" + locationName + ")")
        publishProgress("Complete", 1f, 0f, null)
        SpeedOutcome(down.mbps, up.mbps, ping, jitter, down.averageMbps, down.peakMbps, up.averageMbps, up.peakMbps, loadedPing, loadedJitter, failed, totalProbes, null, null, resolvedAddress, dnsLookupMs, down.dataMbps, up.dataMbps, down.bytes + up.bytes)
    }
}
