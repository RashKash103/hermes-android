// The e2e's stand-in for Tasker (docs/tasker.md, "Testing"): it holds Tasker's half of the two
// protocols the app speaks, under its own package name. Only the app's debug and minified builds
// know that name. Never published.
plugins {
  alias(libs.plugins.android.application)
}

android {
  namespace = "io.github.rashkash103.faketasker"
  compileSdk {
    version = release(37) { minorApiLevel = 2 }
  }
  defaultConfig {
    applicationId = "io.github.rashkash103.faketasker"
    minSdk = 36
    targetSdk = 37
    versionCode = 1
    versionName = "1"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
}

kotlin {
  jvmToolchain(21)
}
