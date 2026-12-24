plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.baselineprofile)
}

// Optional local-only CarPlay accessory identity (see vendor/diplay docs). Ordinary builds
// contain no credentials; CarPlay then reports that authentication assets are missing.
val localAuthenticationAssets = providers.environmentVariable("DIPLAY_AUTH_ASSETS_DIR")
    .orNull?.let { file(it).canonicalFile }

// About shows the CarPlay engine's own version. DiPlay keeps it in its (unbuilt) :mobile module,
// so read it from there; a subtree pull then updates About without a CarLink change.
val diPlayVersionName: String = Regex("""versionName\s*=\s*"([^"]+)"""")
    .find(rootProject.file("vendor/diplay/mobile/build.gradle.kts").readText())
    ?.groupValues?.get(1) ?: "unknown"

/**
 * Copies the GPL-3.0 and AGPL-3.0 texts from the vendored engines into the APK's assets, so
 * About > Open-source licenses can show the full terms CarLink is distributed under.
 */
abstract class CarLinkLicenseAssets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val agplText: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val gplText: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = outputDir.get().asFile.resolve("carlink-licenses")
        dir.deleteRecursively()
        dir.mkdirs()
        agplText.get().asFile.copyTo(dir.resolve("AGPL-3.0.txt"))
        gplText.get().asFile.copyTo(dir.resolve("GPL-3.0.txt"))
    }
}

// The languages CarLink is translated into: every values-<qualifier> folder of :app or :carlink-core
// that holds texts in a carlink_*.xml (docs/TRANSLATING.md). Adding the folders is all it takes: the
// APK's language filter, Android's per-app language list and Settings › General › Language follow.
val textFolders = listOf("app/src/main/res", "carlink-core/src/main/res").map(rootProject::file)
val carLinkLanguages: List<String> = textFolders
    .flatMap { it.listFiles().orEmpty().toList() }
    .filter { dir -> dir.name.startsWith("values-") && dir.listFiles().orEmpty().any { file ->
        file.name.startsWith("carlink_") && file.extension == "xml" && Regex("<(string|plurals)\\s").containsMatchIn(file.readText())
    } }
    .map { it.name.removePrefix("values-") }.distinct().sorted()

/** A resource qualifier as a BCP 47 tag: pt-rBR → pt-BR, b+sr+Latn → sr-Latn. */
fun languageTag(qualifier: String): String =
    if (qualifier.startsWith("b+")) qualifier.removePrefix("b+").replace('+', '-') else qualifier.replace("-r", "-")
val carLinkLanguageTags: List<String> = listOf("en") + carLinkLanguages.map(::languageTag)

/**
 * What a language needs besides its translation:
 * - xml/locales_config.xml, the languages Android 13+ offers for CarLink in its own settings;
 * - CarLink's words for the engine texts :app rewords (carlink_engine_overrides.xml and any other
 *   name an engine has too) where the translation lacks them. The engines have their own
 *   translations, and Android prefers those to our English: a French screen would name DiPlay.
 * With English alone only the list is written.
 */
abstract class CarLinkLanguageResources : DefaultTask() {
    /** Qualifier → BCP 47 tag of each translation. */
    @get:Input abstract val languages: MapProperty<String, String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val ownResources: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val engineResources: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private val string = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

    /** Folder qualifier ("" for values/) → name → text, over all of [files]. */
    private fun texts(files: Iterable<File>): Map<String, Map<String, String>> = files
        .filter { it.extension == "xml" && it.parentFile.name.substringBefore('-') == "values" }
        .groupBy { it.parentFile.name.removePrefix("values").removePrefix("-") }
        .mapValues { (_, group) -> group.flatMap { file ->
            string.findAll(file.readText().replace(comment, "")).map { it.groupValues[1] to it.groupValues[2] }
        }.toMap() }

    private fun language(qualifier: String) = qualifier.removePrefix("b+").split('-', '+').first()

    @TaskAction
    fun write() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val tags = listOf("en") + languages.get().values
        out.resolve("xml").apply { mkdirs() }.resolve("locales_config.xml").writeText(buildString {
            appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
            appendLine("""<locale-config xmlns:android="http://schemas.android.com/apk/res/android">""")
            tags.forEach { appendLine("""    <locale android:name="$it" />""") }
            appendLine("</locale-config>")
        })
        val own = texts(ownResources.files)
        val english = own[""].orEmpty()
        val translated = languages.get().keys
        // Every engine folder of a translated language: a French-Canadian or es-ES one would win over ours too.
        texts(engineResources.files).forEach { (folder, engine) ->
            val base = translated.firstOrNull { it == folder } ?: translated.filter { language(it) == language(folder) }.minByOrNull { it.length }
                ?: return@forEach
            val missing = english.filterKeys { it in engine && it !in own[folder].orEmpty() }
                .mapValues { (name, text) -> own[base].orEmpty()[name] ?: text }
            if (missing.isEmpty()) return@forEach
            out.resolve("values-$folder").apply { mkdirs() }.resolve("carlink_engine_fallback.xml").writeText(buildString {
                appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                appendLine("<resources>")
                missing.toSortedMap().forEach { (name, text) -> appendLine("""    <string name="$name">$text</string>""") }
                appendLine("</resources>")
            })
        }
    }
}

/** `major.minor.patch` → major * 10000 + minor * 100 + patch (see defaultConfig). */
fun carLinkVersionCode(name: String): Int {
    val parts = Regex("""(\d{1,4})\.(\d{1,2})\.(\d{1,2})""").matchEntire(name)?.destructured?.toList()
        ?: error("versionName must be major.minor.patch with minor and patch below 100: $name")
    return parts[0].toInt() * 10_000 + parts[1].toInt() * 100 + parts[2].toInt()
}

androidComponents {
    onVariants { variant ->
        val licenses = tasks.register<CarLinkLicenseAssets>("${variant.name}CarLinkLicenseAssets") {
            agplText.set(rootProject.file("vendor/diauto/LICENSE"))
            gplText.set(rootProject.file("vendor/diplay/LICENSE"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(licenses, CarLinkLicenseAssets::outputDir)
        val languages = tasks.register<CarLinkLanguageResources>("${variant.name}CarLinkLanguageResources") {
            languages.set(carLinkLanguages.associateWith(::languageTag))
            ownResources.from(fileTree("src/main/res") { include("values*/*.xml") })
            engineResources.from(fileTree(rootProject.file("vendor")) {
                include("diplay/common/src/main/res/values-*/*.xml", "diplay/shared/src/main/res/values-*/*.xml", "diauto/app/src/main/res/values-*/*.xml")
            })
        }
        variant.sources.res?.addGeneratedSourceDirectory(languages, CarLinkLanguageResources::outputDir)
    }
}

android {
    namespace = "com.carlink.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = providers.gradleProperty("carlink.applicationId").get()
        minSdk = 25
        targetSdk = 37
        // Releases: change versionName only. versionCode = major * 10000 + minor * 100 + patch
        // (1.0.0 → 10000, 1.2.3 → 10203), so minor and patch stay below 100. The in-app updater
        // (update/AppVersion.kt) and scripts/release.sh rely on it; docs/RELEASING.md.
        versionName = "1.0.19"
        versionCode = carLinkVersionCode(versionName!!)
        buildConfigField("String", "LANGUAGES", "\"${carLinkLanguageTags.joinToString(",")}\"")
        buildConfigField("String", "DIPLAY_VERSION_NAME", "\"$diPlayVersionName\"")
        // Field builds for the performance loop (docs/perf/LEDGER.md): `-Pcarlink.field=<label>`
        // adds "-field-<label>" to the version and alternates experiment variants per session.
        val fieldLabel = providers.gradleProperty("carlink.field").orNull?.takeIf { it.isNotBlank() }
        require(fieldLabel == null || Regex("[A-Za-z0-9.]+").matches(fieldLabel)) { "carlink.field must be letters, digits or dots" }
        if (fieldLabel != null) versionNameSuffix = "-field-$fieldLabel"
        buildConfigField("boolean", "FIELD_BUILD", (fieldLabel != null).toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The Android Auto engine library ships two distribution flavors; CarLink uses github.
        missingDimensionStrategy("distribution", "github")
    }

    // Only offline-mfi/ goes into the APK. Adding the whole private folder shipped release/ (the
    // signing key and its passwords) inside every APK from 1.0.0 to 1.0.7.
    localAuthenticationAssets?.let { dir ->
        val onlyMfi = layout.buildDirectory.dir("generated/carlinkAuthAssets").get().asFile
        copy { from(dir.resolve("offline-mfi")); into(onlyMfi.resolve("offline-mfi")) }
        sourceSets.getByName("main").assets.directories.add(onlyMfi.path)
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                providers.environmentVariable("ANDROID_KEYSTORE_PATH")
                    .getOrElse("missing-release-keystore.jks"),
            )
            storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").getOrElse("")
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").getOrElse("")
            keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").getOrElse("")
        }
    }

    // Car stereos and tablets are mostly ARM: arm64-v8a, and armeabi-v7a for the many 32-bit head
    // units. 32-bit x86 is for the Intel head units (Spreadtrum SC9853i, FYT/SYU; j0hann3sk's fork),
    // and an x86_64 device runs it too. x86_64 itself is only for the emulator: debug builds carry
    // it, release builds only with -Pcarlink.emulatorAbi=true (docs/LOW_END_PERFORMANCE.md).
    val deviceAbis = listOf("arm64-v8a", "armeabi-v7a", "x86")
    val releaseEmulatorAbi = providers.gradleProperty("carlink.emulatorAbi").orNull == "true"
    val releaseAbis = if (releaseEmulatorAbi) deviceAbis + "x86_64" else deviceAbis
    // `-Pcarlink.abiSplits=true` (dev.sh build-release, scripts/release.sh): one APK per ABI next to
    // the universal one, all with the same versionCode, so any of them updates any older CarLink.
    // The updater picks one by Build.SUPPORTED_ABIS (update/ReleaseInfo.kt); docs/RELEASING.md.
    splits {
        abi {
            isEnable = providers.gradleProperty("carlink.abiSplits").orNull == "true"
            reset()
            include(*releaseAbis.toTypedArray())
            isUniversalApk = true
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = providers.gradleProperty("carlink.debugApplicationIdSuffix").get()
            versionNameSuffix = "-hud-test"
            ndk { abiFilters += deviceAbis + "x86_64" }
        }
        release {
            ndk { abiFilters += releaseAbis }
            // R8 shrinks and optimizes code and resources, without renaming (-dontobfuscate):
            // app rules in src/main/keepRules/carlink.keep, engine rules in the engines'
            // consumer files (design/RESEARCH_2026-10_R8_PLATFORM.md, phase 1).
            optimization {
                enable = true
            }
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Only the languages CarLink itself has (carLinkLanguages above): the engines carry 20 translations
    // of their own, which would otherwise put a half-translated app and 20 languages into every APK.
    androidResources {
        localeFilters += listOf("en") + carLinkLanguages
        // Engine assets only the engines' own screens load, which CarLink never opens:
        // DiPlayActivity's test tone and backup pages, DiAuto's map picker (MapPickerFragment).
        // Matched by name; the files stay in vendor/.
        ignoreAssetsPatterns += listOf(
            "navigation_test.pcm", "settings-backup.html", "settings-code.html",
            "map_picker.html", "<dir>leaflet",
        )
    }

    packaging {
        // Native libraries deflated in the APK (extractNativeLibs=true): about 6 MB less to
        // download; Android extracts one ABI's libraries at install. Nothing maps a .so straight
        // from the APK (only System.loadLibrary; the app_process tools load no native code).
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt",
                "META-INF/license.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt",
                "META-INF/notice.txt", "META-INF/ASL2.0", "META-INF/*.kotlin_module",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                // Bouncy Castle's Picnic (post-quantum signature) tables, 1.2 MB: neither engine
                // uses Picnic, and only Picnic's own classes read them.
                "org/bouncycastle/pqc/crypto/picnic/*.properties",
                // Its German certificate-path messages (a developer text, never shown).
                "org/bouncycastle/x509/CertPathReviewerMessages_de.properties",
                // kotlinx-coroutines' debug-agent probes; only read by an attached debug agent.
                "DebugProbesKt.bin",
            )
        }
    }

    lint {
        disable += "PackagedPrivateKey"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// Stability: see compose-stability.conf.
// `-Pcarlink.composeReports=true`: the Compose compiler's stability reports and metrics in
// app/build/compose_compiler/ (which composables skip, which classes are unstable). A debugging
// aid only; ordinary builds do not write them.
composeCompiler {
    // Immutable value classes from :carlink-core and read-only collections count as stable.
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
    if (providers.gradleProperty("carlink.composeReports").orNull == "true") {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }
}

// Baseline and startup profiles recorded by :baselineprofile on a CarLink emulator
// (docs/LOW_END_PERFORMANCE.md "Round 2"). The generated files are committed under
// src/release/generated/baselineProfiles/ and merged with the hand-written src/main/baseline-prof.txt
// and :carlink-core's; a normal build never runs the generator.
baselineProfile {
    automaticGenerationDuringBuild = false
    // The startup profile lets R8 put start-up classes first in classes.dex (dex layout).
    dexLayoutOptimization = true
}

// Screenshot gallery (docs/screenshots): `./gradlew :app:recordScreenshots` renders every
// registered screen state with Robolectric and rewrites the PNGs. Ordinary test runs skip it.
val recordingScreenshots = gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "recordScreenshots" } ||
    providers.gradleProperty("carlink.screenshots").orNull == "true"
val repoRootPath: String = rootDir.path
tasks.withType<Test>().configureEach {
    systemProperty("carlink.repoRoot", repoRootPath)
    systemProperty("carlink.screenshots", recordingScreenshots.toString())
    providers.gradleProperty("carlink.gallery.areas").orNull?.let { systemProperty("carlink.gallery.areas", it) }
    // `-Pcarlink.only=<regex>` renders only the images whose file name matches (fast iteration).
    systemProperty("carlink.screenshots.only", providers.gradleProperty("carlink.only").orNull ?: "")
    if (recordingScreenshots && name == "testDebugUnitTest") {
        filter.includeTestsMatching("com.carlink.app.gallery.*")
        outputs.upToDateWhen { false }
        maxHeapSize = "3g"
    }
}
tasks.register("recordScreenshots") {
    group = "verification"
    description = "Renders the CarLink UI gallery into docs/screenshots."
    dependsOn("testDebugUnitTest")
}

dependencies {
    implementation(project(":carlink-core"))
    implementation(project(":carplay-common"))
    implementation(project(":carplay-shared"))
    implementation(project(":androidauto"))
    // Kotlin 2.4 needs AapProjectionActivity's AppCompatActivity supertype visible for `is` checks;
    // the APK gets appcompat at runtime from :androidauto (same version).
    compileOnly("androidx.appcompat:appcompat:1.6.1")

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.app.projected)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation("androidx.lifecycle:lifecycle-runtime-compose:${libs.versions.lifecycleRuntimeKtx.get()}")
    // Hands the APK's baseline profile to ART on a sideloaded install (no Play Store to do it);
    // declared explicitly rather than relying on Compose pulling it in.
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:${libs.versions.lifecycleRuntimeKtx.get()}")
    debugImplementation(libs.androidx.compose.ui.tooling)
    // QR codes for source and project links in About (the catalog's version; it also wins over the
    // Android Auto engine's own 3.5.3).
    implementation(libs.zxing.core)
    constraints {
        // car-app and media3 bring Guava 31.1 / 33.3.1 (GHSA-xxph-c9ww-hj94, unbounded allocation
        // when deserializing CompactHashMap and friends). CarLink never Java-deserializes, so this
        // only keeps dependency scanners quiet; drop it once those libraries move past 33.7.2.
        implementation(libs.guava) { because("GHSA-xxph-c9ww-hj94 is fixed in 33.7.2-android") }
    }

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.17")
}
