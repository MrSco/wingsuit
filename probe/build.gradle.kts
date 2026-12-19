plugins { id("com.android.application") }

// Diagnostic app for Quest bring-up. Not shipped; see probe/README.md.
android {
    namespace = "dev.wingsuit.probe"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.wingsuit.probe"
        minSdk = 33
        targetSdk = 34
        versionCode = 1
        versionName = "0.0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
