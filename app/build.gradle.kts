import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
require(Regex("\\d+\\.\\d").matches(appVersion)) { "appVersion must look like 1.0" }
val appVersionCode = appVersion.split(".").let { it[0].toInt() * 10 + it[1].toInt() }

android {
    namespace = "com.speedtester.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.speedtester.app"
        minSdk = 26
        targetSdk = 37
        versionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull() ?: appVersionCode
        versionName = appVersion + ((findProperty("appVersionSuffix") as String?) ?: "")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        getByName("debug") { versionNameSuffix = "-debug" }
        release {
            // CI signs the unsigned release APK using the encrypted MRadio signing material.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.compose.ui:ui:1.13.1")
    implementation("androidx.compose.ui:ui-tooling-preview:1.13.1")
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.2")
    implementation("org.json:json:20261213")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling:1.13.1")
}

dependencies {
    // The updater's official provider is an implementation/runtime edge.
    // The explicit host-only protected manifest provider also needs its
    // exact class on the compile classpath for Android lint.
    implementation("dev.rikka.shizuku:provider:13.1.5") {
        version { strictly("13.1.5") }
    }
    implementation("dev.n2k02:theme:0.1.0-exp-bbf520932885") {
        version { strictly("0.1.0-exp-bbf520932885") }
    }
        implementation("dev.n2k02:updater:0.1.0-exp-11a68d0c2f74") {
        version { strictly("0.1.0-exp-11a68d0c2f74") }
    }
}

 
// Shared updater compatibility contract: every Android build must use a pinned
// dev.n2k02:updater version >= 0.1.19. This task is also available standalone.
val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    group = "verification"
    description = "Reject missing, dynamic, or outdated shared Android updater dependencies"
    doLast {
        val updaterDependencies = configurations
            .filter { it.name == "implementation" || it.name == "api" || it.name.endsWith("Implementation") }
            .flatMap { it.dependencies }
            .filter { it.group == "dev.n2k02" && it.name == "updater" }
        check(updaterDependencies.isNotEmpty()) {
            "Missing dev.n2k02:updater dependency. Require a pinned version >= 0.1.19."
        }
        updaterDependencies.forEach { dependency ->
            val version = dependency.version ?: error("dev.n2k02:updater must have a pinned version >= 0.1.19")
            // This one reviewed immutable updater is admitted only with the checksum gate below.
            if (version == "0.1.0-exp-11a68d0c2f74") return@forEach
            val segments = version.split('.').map { it.toIntOrNull() }
            check(segments.size >= 3 && segments.all { it != null }) {
                "dev.n2k02:updater:$version is not a pinned numeric release version."
            }
            val different = segments.filterNotNull().zip(listOf(0, 1, 19))
                .firstOrNull { (actual, minimum) -> actual != minimum }
            check(different == null || different.first > different.second) {
                "dev.n2k02:updater:$version is outdated; require >= 0.1.19."
            }
        }
    }
}
// preBuild precedes both release and debug APK builds; check covers verification.
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifySharedUpdaterVersion)
}


// Material3's expressive APIs are alpha ABI. Check the selected module, not
// merely the declaration: a BOM or transitive dependency can silently change it.
val verifyComposeMaterial3RuntimeAbi by tasks.registering {
    group = "verification"
    doLast {
        val expected = "1.6.0-alpha03"
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val selected = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
            val shizukuProviders = selected.filter { it.group == "dev.rikka.shizuku" && it.name == "provider" }.map { it.version }.toSet()
            check(shizukuProviders == setOf("13.1.5")) { "$name resolved unexpected Shizuku provider $shizukuProviders" }
            val shared = selected.filter { it.group == "dev.n2k02" && it.name in setOf("theme", "updater") }
                .associate { it.name to it.version }
            check(shared == mapOf("theme" to "0.1.0-exp-bbf520932885", "updater" to "0.1.0-exp-11a68d0c2f74")) {
                "$name resolved shared packages $shared; expected published theme 0.1.0-exp-bbf520932885 and updater 0.1.0-exp-11a68d0c2f74."
            }
            val versions = selected.filter { it.group == "androidx.compose.material3" && it.name in setOf("material3", "material3-android") }
            check(versions.any { it.name == "material3" } && versions.all { it.version == expected }) {
                "$name resolved Material3 $versions; expected $expected. Review expressive ABI before changing the pin."
            }
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}


/** Register generated JNI sources with AGP, so debug/release builds both package the exact native output. */
abstract class BuildRustThroughput @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val nativeSource: DirectoryProperty

    @get:Internal
    abstract val sdkDirectory: DirectoryProperty

    @get:Internal
    abstract val cargoTargetDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun buildLibraries() {
        execOps.exec {
            commandLine("bash", nativeSource.file("build.sh").get().asFile.absolutePath,
                "android", outputDirectory.get().asFile.absolutePath,
                cargoTargetDirectory.get().asFile.absolutePath, sdkDirectory.get().asFile.absolutePath)
        }
    }
}

val buildRustThroughput = tasks.register<BuildRustThroughput>("buildRustThroughput") {
    nativeSource.set(rootProject.layout.projectDirectory.dir("native/throughput"))
    sdkDirectory.set(androidComponents.sdkComponents.sdkDirectory)
    cargoTargetDirectory.set(layout.buildDirectory.dir("rust-throughput-target"))
    outputDirectory.set(layout.buildDirectory.dir("generated/rust-throughput-jni"))
}
androidComponents.onVariants { variant ->
    requireNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(
        buildRustThroughput, BuildRustThroughput::outputDirectory)
}

// A real JNI parity and timing test runs whenever the host library is supplied by CI.
// Normal JVM-only unit tests retain a tested Kotlin fallback without requiring a host compiler.
tasks.withType<Test>().configureEach {
    providers.environmentVariable("SPEEDTESTER_NATIVE_TEST_LIB_DIR").orNull?.let { dir ->
        systemProperty("java.library.path", dir)
        systemProperty("speedtester.requireNative", "true")
        testLogging.showStandardStreams = true
    }
}

// Immutable official package: NetworkCore push 53041860016, publication job 164254062610.
// Verify fetched AAR digest and four ABI/classpath gates before assembling.
val arneVersion = "0.1.0-exp-0da0bf8b156e"
val arneSha256 = "274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"
require(Regex("0\\.1\\.0-exp-[a-f0-9]{12}").matches(arneVersion)) {
    "ARNE requires a published immutable experimental version"
}
require(Regex("[a-f0-9]{64}").matches(arneSha256)) { "ARNE requires the verified AAR SHA-256" }
dependencies { implementation("dev.n2k02:networkcore:" + arneVersion) }

val verifyNetworkCoreArtifact by tasks.registering {
    group = "verification"
    doLast {
        val exact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:networkcore:" + arneVersion + "@aar")
        ).apply { isTransitive = false }.singleFile
        val messageDigest = MessageDigest.getInstance("SHA-256")
        exact.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n > 0) messageDigest.update(buffer, 0, n)
            }
        }
        val actual = messageDigest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(actual == arneSha256) { "NetworkCore AAR checksum mismatch" }
        ZipFile(exact).use { aar ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
                check(aar.getEntry("jni/" + abi + "/libn2k02_network_jni.so") != null) { "NetworkCore ABI missing: " + abi }
        }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val selected = configurations.getByName(name).incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
                .filter { it.group == "dev.n2k02" && it.name == "networkcore" }
                .map { it.version }.toSet()
            check(selected == setOf(arneVersion)) { "Unexpected resolved NetworkCore version in " + name }
        }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyNetworkCoreArtifact)
}


// Independently read back the reviewed staged/signed/R8 tested publication (Updater PR #48, exact 11a68d0c2f74).
val verifyExperimentalUpdaterArtifact = tasks.register("verifyExperimentalUpdaterArtifact") {
    group = "verification"
    description = "Require the reviewed immutable updater AAR and exact NetworkCore dependency edge"
    doLast {
        val updaterVersion = "0.1.0-exp-11a68d0c2f74"
        val networkCoreVersion = "0.1.0-exp-0da0bf8b156e"
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:updater:$updaterVersion@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == "163ef0ec28efa79f458cea2901d2da613fb25ce2d61aad7d2fc956963621f698") {
            "Shared updater experimental AAR checksum mismatch"
        }
        ZipFile(artifact).use { aar ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
                check(aar.getEntry("jni/$abi/libn2k02_updater_metadata.so") != null) { "Updater native metadata ABI missing: $abi" }
        }
        for (name in listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath")) {
            val graph = configurations.getByName(name).incoming.resolutionResult
            val updater = graph.allComponents.mapNotNull { it.moduleVersion }
                .filter { it.group == "dev.n2k02" && it.name == "updater" }.map { it.version }.toSet()
            check(updater == setOf(updaterVersion)) { "$name selected unexpected shared updater $updater" }
            if (name.endsWith("RuntimeClasspath")) {
                val edges = graph.allDependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                    .filter { it.from.moduleVersion?.group == "dev.n2k02" && it.from.moduleVersion?.name == "updater" }
                    .filter { it.requested is org.gradle.api.artifacts.component.ModuleComponentSelector }
                    .map { it.requested as org.gradle.api.artifacts.component.ModuleComponentSelector }
                    .filter { it.group == "dev.n2k02" && it.module == "networkcore" }.map { it.version }.toSet()
                check(edges == setOf(networkCoreVersion)) { "$name updater requested unexpected NetworkCore $edges" }
            }
        }
        println("Verified exact experimental updater AAR and transitive NetworkCore dependency edge")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyExperimentalUpdaterArtifact)
}


// Independently verified publication and signed consumer (Theme PR #26, run 53160049197).
// Only the reviewed theme and updater modules are forced; the NetworkCore/Material3 guards remain.
val dashboardThemeVersion = "0.1.0-exp-bbf520932885"
val dashboardThemeSha256 = "dcb9757972cdc9c35683446157456371b9269a3ceb307e1c4f830e2b3878b812"
configurations.configureEach {
    resolutionStrategy.force("dev.n2k02:theme:$dashboardThemeVersion", "dev.n2k02:updater:0.1.0-exp-11a68d0c2f74")
}
val verifyDashboardThemeArtifact = tasks.register("verifyDashboardThemeArtifact") {
    group = "verification"
    doLast {
        val artifact = configurations.detachedConfiguration(
            dependencies.create("dev.n2k02:theme:$dashboardThemeVersion@aar")
        ).apply { isTransitive = false }.singleFile
        val digest = MessageDigest.getInstance("SHA-256").digest(artifact.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(digest == dashboardThemeSha256) { "Shared dashboard Theme AAR checksum mismatch" }
        println("Verified immutable dashboard Theme AAR $dashboardThemeVersion")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyDashboardThemeArtifact)
}
