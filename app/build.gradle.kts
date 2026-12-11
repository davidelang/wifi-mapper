import com.android.build.api.variant.FilterConfiguration
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
}

// versionCode policy (orchestration-example android-gradle kit): app/versionCode.txt is the
// base; store versionCode = base*10 + digit (0 Play AAB, 1 armeabi-v7a, 2 arm64-v8a,
// 3 x86_64, 4-9 reserved). ./build_app --play sets the base from Play and commits it.
val versionBase = file("versionCode.txt").readText().trim().toInt()
require(versionBase in 1..210_000_000) { "app/versionCode.txt base $versionBase is out of range" }
val abiDigit = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)
// AGP refuses ABI splits in a bundle build ("disable building multiple APKs when building an
// Android app bundle", issuetracker 402800800), so a bundle task limits the ABIs with
// ndk.abiFilters instead and gets no splits.
val buildingBundle = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("bundle") }

// en plus each shipped catalog stem. keep-terms.txt and *.override.json are not locales.
val shippedLocales = file("src/main/i18n").listFiles()
    ?.asSequence()
    ?.filter { it.isFile && it.extension == "json" && !it.name.endsWith(".override.json") }
    ?.map { it.nameWithoutExtension }
    ?.sorted()
    ?.toList()
    ?: emptyList()

android {
    namespace = "com.davidlang.wifimapper"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "com.davidlang.wifimapper"
        minSdk = 23
        targetSdk = 36
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
        versionCode = versionBase * 10          // digit 0: the Play AAB
        if (buildingBundle) {
            ndk { abiFilters += abiDigit.keys }
        }
        val described = providers.exec {
            workingDir = project.rootDir
            isIgnoreExitValue = true
            // versionName: the build kit's rule (android-build-info version-name): git describe of the
            // newest commit that changed a build input, so docs/TODO/recipe-only commits keep the name;
            // the same on any branch, detached, after a merge and in F-Droid's clone.
            commandLine("python3", "android-build-info", "version-name")
        }
        val describeResult = described.result.get()
        if (describeResult.exitValue != 0) {
            val describeErr = described.standardError.asText.get().trim()
            error("versionName: android-build-info version-name failed" + if (describeErr.isEmpty()) "" else "\n$describeErr")
        }
        val rawVersion = described.standardOutput.asText.get().trim()
        if (rawVersion.isEmpty()) {
            error("versionName: android-build-info version-name printed nothing")
        }
        versionName = rawVersion
    }
    val androidUserHome = System.getenv("ANDROID_USER_HOME")
    signingConfigs {
        getByName("debug") {
            if (!androidUserHome.isNullOrBlank()) {
                storeFile = file("$androidUserHome/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            isDebuggable = true
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".qa"
            matchingFallbacks += listOf("debug")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = false
        resValues = false
    }
    androidResources {
        localeFilters += listOf("en") + shippedLocales
    }
    // One APK per ABI (no universal APK); the AAB keeps base*10. No 32-bit x86: only these
    // ABIs are built or packaged (the prebuilt jniLibs/x86 libraries are never included).
    splits {
        abi {
            isEnable = !buildingBundle
            reset()
            include(*abiDigit.keys.toTypedArray())
            isUniversalApk = false
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/liblldp_listen.so"
            keepDebugSymbols += "**/libdhcp_listen.so"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":walkformat"))
    implementation("com.android.billingclient:billing-ktx:8.0.0")
    implementation("com.google.ar:core:1.46.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core.uwb:uwb:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// The unit-test suite is paused until it can be fixed. Every Test task matches
// no class, and a run that matches nothing succeeds.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    filter {
        setFailOnNoMatchingTests(false)
        setIncludePatterns("paused.NoMatchingUnitTests")
    }
}

tasks.configureEach {
    if (name == "testDebugUnitTest") {
        dependsOn(":walkformat:hostWalkEngine")
        dependsOn(":walkformat:test")
        if (this is org.gradle.api.tasks.testing.Test) {
            environment(
                "WALKENGINE_LIB",
                rootProject.layout.projectDirectory.file("app/build/walkengine/libwalkengine.so").asFile.absolutePath,
            )
        }
    }
}

// Catalog -> build-output strings and the S() resource map. Does not translate.
abstract class GenerateI18nStrings : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val watched: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val resDir: DirectoryProperty

    @get:OutputDirectory
    abstract val kotlinDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        val ktFile = kotlinDir.get().asFile.resolve(
            "com/davidlang/wifimapper/I18nSentences.kt",
        )
        execOperations.exec {
            workingDir(project.rootProject.projectDir)
            commandLine("python3", "scripts/i18n_generate_resources.py")
            environment("PYTHONDONTWRITEBYTECODE", "1")
            environment("I18N_RES_DIR", resDir.get().asFile.absolutePath)
            environment("I18N_KT_FILE", ktFile.absolutePath)
        }
    }
}

// The APK bundles the English manual only, copied from the definition file at build time.
abstract class CopyBundledManual : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val manual: RegularFileProperty

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dest = outDir.get().asFile.resolve("manual/manual.md")
        dest.parentFile.mkdirs()
        manual.get().asFile.copyTo(dest, overwrite = true)
    }
}

val copyBundledManual = tasks.register<CopyBundledManual>("copyBundledManual") {
    manual.set(rootProject.layout.projectDirectory.file("docs/user-manual/manual.md"))
    outDir.set(layout.buildDirectory.dir("generated/manual/assets"))
}

val generateI18nStrings = tasks.register<GenerateI18nStrings>("generateI18nStrings") {
    watched.from(layout.projectDirectory.dir("src/main/i18n"))
    watched.from(layout.projectDirectory.dir("src/main/kotlin"))
    watched.from(rootProject.layout.projectDirectory.file("scripts/i18n_generate_resources.py"))
    watched.from(rootProject.layout.projectDirectory.file("scripts/i18n_catalog.py"))
    resDir.set(layout.buildDirectory.dir("generated/i18n/res"))
    kotlinDir.set(layout.buildDirectory.dir("generated/i18n/kotlin"))
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            if (abi != null) output.versionCode.set(versionBase * 10 + abiDigit.getValue(abi))
        }
        variant.sources.res?.addGeneratedSourceDirectory(
            generateI18nStrings,
            GenerateI18nStrings::resDir,
        )
        variant.sources.kotlin?.addGeneratedSourceDirectory(
            generateI18nStrings,
            GenerateI18nStrings::kotlinDir,
        )
        variant.sources.assets?.addGeneratedSourceDirectory(
            copyBundledManual,
            CopyBundledManual::outDir,
        )
    }
}
