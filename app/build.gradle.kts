import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.sonyericsson.music"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.sonyericsson.walkman"
        minSdk = 26
        targetSdk = 36
        versionCode = 17435664
        versionName = "9.4.A.0.33"
    }

    signingConfigs {
        create("sony") {
            val ks = file("D:/ANTIGRAVITY/SONY/tools/sony_app.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "sonykey"
                keyPassword = "android"
            }
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        debug {
            val ks = file("D:/ANTIGRAVITY/SONY/tools/sony_app.keystore")
            if (ks.exists()) {
                signingConfig = signingConfigs.getByName("sony")
            }
        }
        release {
            val ks = file("D:/ANTIGRAVITY/SONY/tools/sony_app.keystore")
            if (ks.exists()) {
                signingConfig = signingConfigs.getByName("sony")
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
        isCoreLibraryDesugaringEnabled = true
    }

    tasks.withType<KotlinCompile> {
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.drawerlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.preference.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.material)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation(libs.coil)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // NewPipeExtractor runtime dependencies & desugaring
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("org.mozilla:rhino:1.8.1")
    implementation("org.mozilla:rhino-engine:1.8.1")
    implementation("com.google.protobuf:protobuf-javalite:4.35.1")
    implementation("com.google.code.findbugs:jsr305:3.0.2")
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
