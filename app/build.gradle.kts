import java.util.Properties
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystoreProperties = Properties().apply {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.exists()) {
        propsFile.inputStream().use(::load)
    }
}

fun signingValue(propertyName: String, envName: String): String? {
    val fromFile = keystoreProperties.getProperty(propertyName)?.trim().orEmpty()
    if (fromFile.isNotEmpty()) return fromFile
    val fromEnv = System.getenv(envName)?.trim().orEmpty()
    return fromEnv.ifEmpty { null }
}

fun releaseValue(gradlePropertyName: String, envName: String): String? {
    val fromGradle = providers.gradleProperty(gradlePropertyName).orNull?.trim().orEmpty()
    if (fromGradle.isNotEmpty()) return fromGradle
    val fromEnv = System.getenv(envName)?.trim().orEmpty()
    return fromEnv.ifEmpty { null }
}

fun parseReleaseDate(raw: String?): LocalDate {
    if (raw.isNullOrBlank()) return LocalDate.now(ZoneOffset.UTC)
    val normalized = raw.trim().replace("-", "")
    require(normalized.length == 8 && normalized.all(Char::isDigit)) {
        "Release date must use YYYYMMDD or YYYY-MM-DD. Received: $raw"
    }
    return LocalDate.parse(normalized, DateTimeFormatter.BASIC_ISO_DATE)
}

fun parseReleaseSequence(raw: String?): Int {
    if (raw.isNullOrBlank()) return 0
    val parsed = raw.toIntOrNull()
        ?: error("Release sequence must be a number between 0 and 99. Received: $raw")
    require(parsed in 0..99) {
        "Release sequence must be between 0 and 99. Received: $raw"
    }
    return parsed
}

val releaseDate = parseReleaseDate(releaseValue("ervVersionDate", "ERV_VERSION_DATE"))
val releaseSequence = parseReleaseSequence(releaseValue("ervVersionSequence", "ERV_VERSION_SEQUENCE"))
val releaseVersionNameDate = releaseDate.format(DateTimeFormatter.ofPattern("yyyy.MM.dd"))
val releaseVersionName = if (releaseSequence == 0) {
    releaseVersionNameDate
} else {
    "$releaseVersionNameDate.$releaseSequence"
}
val releaseVersionCode = releaseDate.format(DateTimeFormatter.BASIC_ISO_DATE).toInt() * 100 + releaseSequence

val releaseStoreFile = signingValue("storeFile", "ERV_RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("storePassword", "ERV_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "ERV_RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "ERV_RELEASE_KEY_PASSWORD")
val hasReleaseSigning =
    !releaseStoreFile.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.erv.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.erv.app"
        minSdk = 26
        targetSdk = 34
        versionCode = releaseVersionCode
        versionName = releaseVersionName
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = false
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// Android Gradle Plugin does not create the Java plugin's `testClasses` task; some IDE actions still request
// `:app:testClasses`. Wire it to unit test compilation so those builds succeed.
tasks.register("testClasses") {
    group = "verification"
    description = "Compiles debug unit test sources (Java plugin lifecycle parity)."
    dependsOn("compileDebugUnitTestKotlin")
}

tasks.register("printReleaseVersion") {
    group = "help"
    description = "Prints the resolved ERV versionName and versionCode."
    doLast {
        println("ERV versionName=$releaseVersionName")
        println("ERV versionCode=$releaseVersionCode")
        println("ERV versionDate=${releaseDate.format(DateTimeFormatter.BASIC_ISO_DATE)}")
        println("ERV versionSequence=$releaseSequence")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")

    // Jetpack Compose (BOM 2025.05.01 -> UI 1.8.x for ContentType autofill)
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.8.2")

    // Coroutines & Lifecycle
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // CameraX (barcode + private QR scan)
    val cameraVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraVersion")
    implementation("androidx.camera:camera-camera2:$cameraVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraVersion")
    implementation("androidx.camera:camera-view:$cameraVersion")
    // On-device QR decoding for server setup (no network/telemetry)
    implementation("com.google.zxing:core:3.5.3")
    // Supplement product barcode scan (ML Kit)
    implementation("com.google.mlkit:barcode-scanning:17.2.0")

    // DataStore (user preferences: theme, etc.)
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // Nostr WebSocket (OkHttp)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Sends what is waiting for the server once there is a network, also with the app closed
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // JSON serialization
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")

    // secp256k1 for Schnorr signing + key derivation (plan §6, NIP-42)
    implementation("fr.acinq.secp256k1:secp256k1-kmp-jni-android:0.15.0")

    // Crypto: ChaCha20-Poly1305 for NIP-44 on all API levels
    implementation("org.bouncycastle:bcprov-jdk18on:1.77")

    // Secure key storage (plan §6.1)
    implementation("androidx.security:security-crypto:1.0.0")

    testImplementation("junit:junit:4.13.2")
    // Signs with a made-up key on the computer that runs the tests
    testImplementation("fr.acinq.secp256k1:secp256k1-kmp-jni-jvm:0.15.0")
    // Relays that hear everything the app would send
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Real SQLite for the tests of the app's own database (com.erv.app.local.Sql)
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
}
