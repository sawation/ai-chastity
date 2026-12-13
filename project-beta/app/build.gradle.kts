plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val siwcPreview = providers.gradleProperty("siwcPreview").map(String::toBoolean).orElse(false)
val bridgeSoftwareOnly = providers.gradleProperty("bridgeSoftwareOnly").map(String::toBoolean).orElse(false)
check(!bridgeSoftwareOnly.get() || !siwcPreview.get()) { "Use the existing ProjectBeta debug package for the software-only build." }
val privateD1Assets = providers.gradleProperty("privateD1Assets").orNull?.let(::file)

android {
    namespace = "com.roulete.chastity"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.roulete.chastity"
        minSdk = 26
        targetSdk = 35
        versionCode = if (bridgeSoftwareOnly.get()) 18 else 14
        versionName = "0.1.3"
        manifestPlaceholders["launcherLabel"] = "@string/app_name"
        buildConfigField("boolean", "ENABLE_DEBUG_TOOLS", "false")
        buildConfigField("boolean", "BRIDGE_SOFTWARE_RUNTIME", "false")
    }

    sourceSets.getByName("release").java.srcDir("src/hardware/java")
    sourceSets.getByName("debug").apply {
        java.srcDir(if (bridgeSoftwareOnly.get()) "src/software/java" else "src/hardware/java")
        if (bridgeSoftwareOnly.get()) {
            manifest.srcFile("src/software/AndroidManifest.xml")
            res.srcDir("src/software/res")
        }
    }

    if (privateD1Assets != null) {
        check(privateD1Assets.canonicalFile.isDirectory && !privateD1Assets.canonicalFile.toPath().startsWith(rootDir.canonicalFile.toPath()))
        sourceSets.getByName("debug").assets.srcDir(privateD1Assets)
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = true
        warningsAsErrors = false
        disable += setOf("ObsoleteLintCustomCheck", "UnusedResources")
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "BRIDGE_SOFTWARE_RUNTIME", bridgeSoftwareOnly.get().toString())
            buildConfigField("boolean", "ENABLE_DEBUG_TOOLS", "true")
            applicationIdSuffix = if (siwcPreview.get()) ".siwcpreview" else ".debug"
            if (siwcPreview.get()) manifestPlaceholders["launcherLabel"] = "Project Beta SIWC"
        }
        release {
            buildConfigField("boolean", "ENABLE_DEBUG_TOOLS", "false")
            signingConfig = signingConfigs.getByName("debug")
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val roomVersion = "2.8.4"

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    ksp("androidx.room:room-compiler:$roomVersion")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.work:work-runtime:2.10.5")
}
