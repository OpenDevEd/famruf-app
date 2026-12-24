import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// Step 0 configuration (see docs/step0.md).
//
// Credentials are read at build time from a secrets folder that is NOT part
// of this repository: by default `../secrets` relative to the repository root
// (a local, gitignored symlink), or the folder named by FAMRUF_SECRETS_DIR.
// Expected files:
//   livekit.env                    LIVEKIT_URL, LIVEKIT_API_KEY, LIVEKIT_API_SECRET
//   firebase/google-services.json  Firebase Android config
//   firebase/service-account.json  Firebase service-account key (FCM sending)
//
// STEP 0 ONLY: the debug build embeds these so that the test phones need no
// server. Anyone holding such an APK holds the keys. Never distribute a debug
// build; step 1 moves token creation and FCM sending to a server.
// Release builds embed nothing.
// ---------------------------------------------------------------------------

val secretsDir: File = (System.getenv("FAMRUF_SECRETS_DIR")?.let { file(it) }
    ?: rootDir.resolve("../secrets"))

fun readEnv(f: File): Map<String, String> =
    if (!f.isFile) emptyMap() else Properties().apply { f.inputStream().use { load(it) } }
        .entries.associate { it.key.toString() to it.value.toString().trim() }

@Suppress("UNCHECKED_CAST")
fun readJson(f: File): Map<String, Any?> =
    if (!f.isFile) emptyMap() else JsonSlurper().parse(f) as Map<String, Any?>

/** Java string literal for buildConfigField. */
fun lit(s: String?): String =
    "\"" + (s ?: "").replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

val appPackage = "net.famruf.main"

val livekit = readEnv(secretsDir.resolve("livekit.env"))
val update = readEnv(secretsDir.resolve("update.env"))
val e2ee = readEnv(secretsDir.resolve("e2ee.env"))
val googleServices = readJson(secretsDir.resolve("firebase/google-services.json"))
val serviceAccount = readJson(secretsDir.resolve("firebase/service-account.json"))

@Suppress("UNCHECKED_CAST")
val firebaseClient: Map<String, Any?> = ((googleServices["client"] as? List<Map<String, Any?>>) ?: emptyList())
    .firstOrNull {
        ((it["client_info"] as? Map<String, Any?>)
            ?.get("android_client_info") as? Map<String, Any?>)?.get("package_name") == appPackage
    } ?: emptyMap()

@Suppress("UNCHECKED_CAST")
val firebaseAppId = (firebaseClient["client_info"] as? Map<String, Any?>)?.get("mobilesdk_app_id") as? String

@Suppress("UNCHECKED_CAST")
val firebaseApiKey = ((firebaseClient["api_key"] as? List<Map<String, Any?>>)?.firstOrNull())?.get("current_key") as? String

@Suppress("UNCHECKED_CAST")
val projectInfo = (googleServices["project_info"] as? Map<String, Any?>) ?: emptyMap()

if (livekit.isEmpty() || googleServices.isEmpty() || serviceAccount.isEmpty()) {
    logger.warn("famruf: secrets not found in $secretsDir; the debug build will run unconfigured")
}

android {
    namespace = appPackage
    compileSdk = 36

    defaultConfig {
        applicationId = appPackage
        minSdk = 26
        targetSdk = 35
        versionCode = 53
        versionName = "0.0.53-step0b"
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }

    buildTypes {
        debug {
            buildConfigField("String", "LIVEKIT_URL", lit(livekit["LIVEKIT_URL"]))
            buildConfigField("String", "LIVEKIT_API_KEY", lit(livekit["LIVEKIT_API_KEY"]))
            buildConfigField("String", "LIVEKIT_API_SECRET", lit(livekit["LIVEKIT_API_SECRET"]))
            buildConfigField("String", "FIREBASE_APP_ID", lit(firebaseAppId))
            buildConfigField("String", "FIREBASE_API_KEY", lit(firebaseApiKey))
            buildConfigField("String", "FIREBASE_PROJECT_ID", lit(projectInfo["project_id"] as? String))
            buildConfigField("String", "FIREBASE_SENDER_ID", lit(projectInfo["project_number"] as? String))
            buildConfigField("String", "SA_CLIENT_EMAIL", lit(serviceAccount["client_email"] as? String))
            buildConfigField("String", "SA_PRIVATE_KEY", lit(serviceAccount["private_key"] as? String))
            buildConfigField("String", "UPDATE_KEY", lit(update["UPDATE_KEY"]))
            buildConfigField("String", "UPDATE_MANIFEST_URL", lit(update["UPDATE_MANIFEST_URL"]))
            buildConfigField("String", "E2EE_KEY", lit(e2ee["E2EE_KEY"]))
        }
        release {
            isMinifyEnabled = false
            for (name in listOf(
                "LIVEKIT_URL", "LIVEKIT_API_KEY", "LIVEKIT_API_SECRET",
                "FIREBASE_APP_ID", "FIREBASE_API_KEY", "FIREBASE_PROJECT_ID",
                "FIREBASE_SENDER_ID", "SA_CLIENT_EMAIL", "SA_PRIVATE_KEY", "UPDATE_KEY",
                "UPDATE_MANIFEST_URL", "E2EE_KEY",
            )) buildConfigField("String", name, lit(""))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("io.livekit:livekit-android:2.32.0")
    implementation("com.google.firebase:firebase-messaging:25.0.1")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    // Map of the Omatelefon's position (0.0.39): OpenStreetMap tiles, no API key.
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    implementation("androidx.work:work-runtime-ktx:2.10.1")

    testImplementation("junit:junit:4.13.2")
}
