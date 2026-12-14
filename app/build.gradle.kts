plugins {
    id("com.android.application") version "9.3.0"
}

android {
    namespace = "com.networkmonitor.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.networkmonitor.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 8
        versionName = "0.3.2"
        testInstrumentationRunner = "com.networkmonitor.app.HotspotTestRunner"
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}

