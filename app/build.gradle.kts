import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.isFile) {
        localPropsFile.inputStream().use { load(it) }
    }
}

fun sha256Hex(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
}

val testAdmobAppId = "ca-app-pub-3940256099942544~3347511713"
val testAdmobBannerId = "ca-app-pub-3940256099942544/9214589741"

val releaseAdmobAppId = (
    localProps.getProperty("admob.app.id")
        ?: System.getenv("ADMOB_APP_ID")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobAppId }

val releaseAdmobBannerId = (
    localProps.getProperty("admob.banner.id")
        ?: System.getenv("ADMOB_BANNER_ID")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobBannerId }

val adminUnlockSalt = localProps.getProperty("admin.unlock.salt")
    ?: "com.cetap.app:admin-unlock:v1"
val configuredAdminCode = (
    localProps.getProperty("admin.unlock.code")
        ?: System.getenv("CETAP_ADMIN_CODE")
    )?.trim().orEmpty()

val debugAdminUnlockHash = sha256Hex(
    "$adminUnlockSalt:${configuredAdminCode.ifEmpty { "cetap-admin-dev" }}"
)
val releaseAdminUnlockHash = if (configuredAdminCode.isNotEmpty()) {
    sha256Hex("$adminUnlockSalt:$configuredAdminCode")
} else {
    ""
}

android {
    namespace = "com.cetap.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cetap.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "ADMIN_UNLOCK_SALT", "\"$adminUnlockSalt\"")
    }

    buildTypes {
        debug {
            // Official Google AdMob test IDs — never use live production IDs in debug builds.
            manifestPlaceholders["admobAppId"] = testAdmobAppId
            buildConfigField(
                "String",
                "ADMOB_BANNER_AD_UNIT_ID",
                "\"$testAdmobBannerId\""
            )
            buildConfigField("String", "ADMIN_UNLOCK_HASH", "\"$debugAdminUnlockHash\"")
        }
        release {
            // Configure admob.app.id and admob.banner.id in local.properties (gitignored)
            // before building release; falls back to official test IDs if unset.
            manifestPlaceholders["admobAppId"] = releaseAdmobAppId
            buildConfigField(
                "String",
                "ADMOB_BANNER_AD_UNIT_ID",
                "\"$releaseAdmobBannerId\""
            )
            // Set admin.unlock.code=<your-secret> in local.properties (gitignored) before building release.
            buildConfigField("String", "ADMIN_UNLOCK_HASH", "\"$releaseAdminUnlockHash\"")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.play.services.ads)
    implementation(libs.billing.ktx)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
