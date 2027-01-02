import org.jetbrains.kotlin.gradle.dsl.JvmTarget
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

val testAdmobAppId = "ca-app-pub-3940256099942544~3347511713"
val testAdmobBannerId = "ca-app-pub-3940256099942544/9214589741"

val releaseAdmobAppId = (
    System.getenv("ADMOB_APP_ID")
        ?: localProps.getProperty("admob.app.id")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobAppId }

val releaseAdmobBannerId = (
    System.getenv("ADMOB_BANNER_ID")
        ?: localProps.getProperty("admob.banner.id")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobBannerId }

val releaseKeystorePath = (
    System.getenv("ANDROID_KEYSTORE_PATH")
        ?: localProps.getProperty("signing.storeFile")
    )?.trim()?.removeSurrounding("\"").orEmpty()
val releaseKeystorePassword = (
    System.getenv("ANDROID_KEYSTORE_PASSWORD")
        ?: localProps.getProperty("signing.storePassword")
    )?.trim().orEmpty()
val releaseKeyAlias = (
    System.getenv("ANDROID_KEY_ALIAS")
        ?: localProps.getProperty("signing.keyAlias")
    )?.trim().orEmpty()
val releaseKeyPassword = (
    System.getenv("ANDROID_KEY_PASSWORD")
        ?: localProps.getProperty("signing.keyPassword")
    )?.trim().orEmpty()

val hasReleaseSigning = releaseKeystorePath.isNotEmpty() &&
    releaseKeystorePassword.isNotEmpty() &&
    releaseKeyAlias.isNotEmpty() &&
    releaseKeyPassword.isNotEmpty()

val strictReleaseCheck = (findProperty("strictReleaseCheck") as? String)?.toBooleanStrictOrNull() == true
if (strictReleaseCheck) {
    require(releaseAdmobAppId != testAdmobAppId) {
        "ADMOB_APP_ID must be configured with a production ID when strictReleaseCheck=true."
    }
    require(releaseAdmobBannerId != testAdmobBannerId) {
        "ADMOB_BANNER_ID must be configured with a production ID when strictReleaseCheck=true."
    }
    require(hasReleaseSigning) {
        "Release signing credentials (ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD) are required when strictReleaseCheck=true."
    }
    require(file(releaseKeystorePath).isFile) {
        "Release keystore file not found at: $releaseKeystorePath"
    }
}

// Local fallback versionCode; CI deploy queries Google Play Console and passes -PappVersionCode=<max + 1>.
val appVersionCode = (findProperty("appVersionCode") as? String)?.toIntOrNull() ?: 7
val appVersionName = (findProperty("appVersionName") as? String)?.trim()?.ifEmpty { null } ?: "1.2.0"

android {
    namespace = "com.cetap.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cetap.app"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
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
        }
        release {
            // Configure ADMOB_APP_ID / ADMOB_BANNER_ID env vars (CI) or admob.app.id / admob.banner.id
            // in local.properties (gitignored); strictReleaseCheck=true blocks accidental test IDs.
            manifestPlaceholders["admobAppId"] = releaseAdmobAppId
            buildConfigField(
                "String",
                "ADMOB_BANNER_AD_UNIT_ID",
                "\"$releaseAdmobBannerId\""
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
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

    packaging {
        jniLibs {
            // androidx.graphics:graphics-path ships pre-stripped without debug symbols
            // and is unused in ceTap (R8 removes all callers in release builds).
            excludes += "**/libandroidx.graphics.path.so"
        }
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

    constraints {
        implementation(libs.androidx.fragment) {
            because("Upgrade transitive androidx.fragment:fragment:1.1.0 from Play Services (Play Console outdated SDK warning)")
        }
    }

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
