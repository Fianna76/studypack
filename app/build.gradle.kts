import java.util.Properties

plugins {
    // AGP 9 compiles Kotlin itself ("built-in Kotlin"), so no kotlin-android plugin is applied.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

val appVersionName = "1.11.0"
val appVersionCode = 18

// The online relay for group games built in by default (game/relay.json); hosts can change it in the game lobby.
@Suppress("UNCHECKED_CAST")
val relayUrl = ((groovy.json.JsonSlurper().parse(rootProject.file("game/relay.json")) as Map<String, Any?>)["url"] as String?).orEmpty()

// Release signing credentials come from a git-ignored keystore.properties file or from
// environment variables (CI). Without them the release build falls back to the debug key,
// so `assembleRelease` still produces an installable APK for testing and sideloading.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}

fun signingValue(key: String, envName: String): String? =
    keystoreProperties.getProperty(key) ?: providers.environmentVariable(envName).orNull

base {
    archivesName.set("StudyPack-$appVersionName")
}

android {
    namespace = "io.github.fianna76.studypack"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        // Its own app, installed beside the main StudyPack (sideload-alarms branch only).
        applicationId = "io.github.fianna76.studypack.alarms"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "RELAY_URL", "\"$relayUrl\"")
    }

    signingConfigs {
        val storeFilePath = signingValue("storeFile", "STUDYPACK_KEYSTORE_FILE")
        if (storeFilePath != null) {
            create("release") {
                storeFile = rootProject.file(storeFilePath)
                storePassword = signingValue("storePassword", "STUDYPACK_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "STUDYPACK_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "STUDYPACK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The group game's player page (shared with the desktop app), served by GameServer from assets/player/.
    sourceSets["main"].assets.srcDir(rootProject.file("game/web"))

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric's Android 16+ runtimes reach into JDK internals for shared memory.
                test.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
            }
        }
    }

    lint {
        lintConfig = file("lint.xml")
        abortOnError = true
        checkDependencies = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Post-quantum crypto tables from Bouncy Castle (a PdfBox dependency, used to read notes
            // PDFs for speed reading). PDF encryption never uses them, and they would add ~4 MB to the APK.
            excludes += "org/bouncycastle/pqc/**"
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(project(":core:quiz"))
    implementation(project(":core:rsvp"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.okhttp)
    implementation(libs.qrcodegen)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.pdfbox.android)
    implementation(libs.jlatexmath.android)
    // Unicode Greek glyphs, used to draw \Omega (see LatexCompat).
    implementation(libs.jlatexmath.android.font.greek)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
