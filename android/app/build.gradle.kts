import java.util.Properties

plugins {
    id("com.android.application")
}

// The web build is the whole app: the APK only hosts it. Run `pnpm build:offline` first.
val webDist = rootDir.resolve("../dist")

// `-PshowroomUrl=https://…` (or ORG_GRADLE_PROJECT_showroomUrl) points the online APK at another web.
val hostedUrl = (findProperty("showroomUrl") as String?)
    ?: "https://frekuent-showroom.vercel.app/"

// Payments API access (brief QIM-488 §4). The client secret must never reach the web's
// JavaScript nor the repository: it comes from local.properties (git-ignored) or a -P /
// ORG_GRADLE_PROJECT_ property, and only the native side uses it.
val localProps = Properties()
rootDir.resolve("local.properties").takeIf { it.exists() }?.inputStream()?.use<java.io.InputStream, Unit> {
    localProps.load(it)
}
fun secret(name: String): String =
    ((findProperty(name) as String?) ?: localProps.getProperty(name) ?: "").trim()
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Every Payments API environment the online APK may serve, as `showroomEnv.<name>.authUrl`,
// `.paymentsUrl`, `.clientCode` and `.clientSecret`. The web picks one by the payments URL
// it was built with (Vercel's VITE_PAYMENTS_URL), so switching environments needs no
// reinstall, while a URL the APK was not built with is still refused.
// The single `showroomAuthUrl`/`showroomPaymentsUrl`/… keys still work as one environment.
val envFields = listOf("authUrl", "paymentsUrl", "clientCode", "clientSecret")
fun paymentsEnvironments(): String {
    val named = localProps.stringPropertyNames()
        .mapNotNull { Regex("""^showroomEnv\.([^.]+)\.""").find(it)?.groupValues?.get(1) }
        .toSortedSet()
        .map { name -> listOf("name" to name) + envFields.map { it to secret("showroomEnv.$name.$it") } }
    val legacy = listOf("name" to "default") + envFields.map {
        it to secret("showroom" + it.replaceFirstChar(Char::uppercase))
    }
    val all = named + listOf(legacy).filter { env -> env.any { it.first == "paymentsUrl" && it.second.isNotEmpty() } }
    fun json(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    return all.joinToString(",", "[", "]") { env ->
        env.joinToString(",", "{", "}") { (k, v) -> json(k) + ":" + json(v) }
    }
}

android {
    namespace = "com.frekuent.showroom"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.frekuent.showroom"
        // Traulux TX86P ships Android 13; 24 leaves room for the YCKJNB totems.
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    // Only the online APK talks to the Payments API (its PaymentsBridge and ShowroomNative
    // live in src/online). The offline one is demo-only and is handed to third parties
    // (screen vendors, fairs), so it carries no bridge, credentials or endpoints.
    fun com.android.build.api.dsl.ApplicationProductFlavor.paymentsAccess() {
        buildConfigField("String", "PAYMENTS_ENVIRONMENTS", quoted(paymentsEnvironments()))
    }

    // Two APKs with different ids so both can sit on the same totem and the operator
    // opens whichever the venue allows.
    flavorDimensions += "web"
    productFlavors {
        // Web bundled in the APK: demo mode, needs no network (fairs).
        create("offline") {
            dimension = "web"
            applicationIdSuffix = ".offline"
            versionNameSuffix = "-offline"
            resValue("string", "app_name", "Showroom Offline")
            buildConfigField("String", "START_URL", "\"https://appassets.androidplatform.net/index.html\"")
        }
        // Loads the hosted web: a redeploy reaches the totem with no reinstall.
        create("online") {
            dimension = "web"
            applicationIdSuffix = ".online"
            versionNameSuffix = "-online"
            resValue("string", "app_name", "Showroom Online")
            buildConfigField("String", "START_URL", "\"$hostedUrl\"")
            paymentsAccess()
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    sourceSets {
        getByName("offline") {
            assets.srcDir(webDist)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.matching { it.name.matches(Regex("preOffline\\w*Build")) }.configureEach {
    doFirst {
        check(webDist.resolve("index.html").exists()) {
            "No web build in $webDist. Run `pnpm build:offline` in the showroom repo first."
        }
    }
}
