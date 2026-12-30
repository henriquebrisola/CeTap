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
    localProps.getProperty("admob.app.id")
        ?: System.getenv("ADMOB_APP_ID")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobAppId }

val releaseAdmobBannerId = (
    localProps.getProperty("admob.banner.id")
        ?: System.getenv("ADMOB_BANNER_ID")
    )?.trim()?.removeSurrounding("\"").orEmpty().ifEmpty { testAdmobBannerId }

android {
    namespace = "com.cetap.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cetap.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
            // Configure admob.app.id and admob.banner.id in local.properties (gitignored)
            // before building release; falls back to official test IDs if unset.
            manifestPlaceholders["admobAppId"] = releaseAdmobAppId
            buildConfigField(
                "String",
                "ADMOB_BANNER_AD_UNIT_ID",
                "\"$releaseAdmobBannerId\""
            )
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
