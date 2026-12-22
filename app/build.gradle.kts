plugins {
    id("com.android.application")
}

// The signing key is never part of the repository. CI passes it through environment variables.
val keystorePath: String? = providers.environmentVariable("SIGNING_KEYSTORE").orNull
val buildNumber: Int = providers.environmentVariable("BUILD_NUMBER").orNull?.toInt() ?: 1

android {
    namespace = "io.github.jakoblau.hikelog"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.jakoblau.hikelog"
        minSdk = 26
        targetSdk = 36
        versionCode = buildNumber
        versionName = providers.environmentVariable("VERSION_NAME").orNull ?: "dev"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = providers.environmentVariable("SIGNING_PASSWORD").get()
                keyAlias = "hike-log"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("androidx.core:core:1.16.0")

    testImplementation("junit:junit:4.13.2")
    // Android only ships stubs of org.json for plain unit tests.
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16")
}
