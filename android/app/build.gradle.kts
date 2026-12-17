import java.net.URI
import java.util.Properties

plugins {
    id("com.android.application")
}

// The web build is the whole app: the APK only hosts it. Run `pnpm build:offline` first.
val webDist = rootDir.resolve("../dist")

// `-PshowroomUrl=https://…` (or ORG_GRADLE_PROJECT_showroomUrl) points the online APK at another web.
val hostedUrl = (findProperty("showroomUrl") as String?)
    ?: "https://frekuent-showroom.vercel.app/"

// Payments API access (brief QIM-488 §4). The client credentials live in Vercel, behind
// the web's /api/token function; the APK only carries the totem key that function asks for.
// It comes from local.properties (git-ignored) or a -P / ORG_GRADLE_PROJECT_ property, never
// from the repository, and only the native side uses it.
val localProps = Properties()
rootDir.resolve("local.properties").takeIf { it.exists() }?.inputStream()?.use<java.io.InputStream, Unit> {
    localProps.load(it)
}
fun secret(name: String): String =
    ((findProperty(name) as String?) ?: localProps.getProperty(name) ?: "").trim()
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// The token function sits next to the hosted web unless `showroomTokenUrl` says otherwise.
val tokenUrl = secret("showroomTokenUrl").ifEmpty {
    URI(hostedUrl).resolve("/api/token").toString()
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
        buildConfigField("String", "TOKEN_URL", quoted(tokenUrl))
        buildConfigField("String", "TOKEN_KEY", quoted(secret("showroomTokenKey")))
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
