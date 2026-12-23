plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
  alias(libs.plugins.hilt)
  alias(libs.plugins.room)
  jacoco
}

// Firebase is configured from Gradle properties (or HERMES_FIREBASE_* env vars in CI)
// instead of google-services.json, so nothing Firebase-specific lives in git and the
// foss flavor never touches Firebase.
fun firebaseValue(name: String): String =
  (providers.gradleProperty("hermes.firebase.$name").orNull
    ?: providers.environmentVariable("HERMES_FIREBASE_${name.uppercase()}").orNull
    ?: "")

// Releases take their version from the tag (v1.2.3 → versionName 1.2.3, versionCode 1002003);
// other builds are 0.1.0-dev.
val releaseVersion: String? = providers.environmentVariable("HERMES_VERSION").orNull?.removePrefix("v")
fun versionCodeOf(version: String): Int {
  val (major, minor, patch) = version.substringBefore('-').split('.').map { it.toInt() } + listOf(0, 0, 0)
  return major * 1_000_000 + minor * 1_000 + patch
}

// Release signing comes from the environment (CI secrets), never from the repository. Without it
// a release build is unsigned, as on any machine but CI.
val releaseKeystore: String? = providers.environmentVariable("HERMES_RELEASE_KEYSTORE_FILE").orNull

android {
  namespace = "io.github.rashkash103.hermes"
  compileSdk {
    version = release(37) { minorApiLevel = 2 }
  }

  defaultConfig {
    applicationId = "io.github.rashkash103.hermes"
    minSdk = 36
    targetSdk = 37
    versionCode = releaseVersion?.let(::versionCodeOf) ?: 1
    versionName = releaseVersion ?: "0.1.0-dev"
    testInstrumentationRunner = "io.github.rashkash103.hermes.HiltTestRunner"
  }

  flavorDimensions += "push"
  productFlavors {
    create("fcm") {
      dimension = "push"
      buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${firebaseValue("projectId")}\"")
      buildConfigField("String", "FIREBASE_APP_ID", "\"${firebaseValue("appId")}\"")
      buildConfigField("String", "FIREBASE_API_KEY", "\"${firebaseValue("apiKey")}\"")
      buildConfigField("String", "FIREBASE_SENDER_ID", "\"${firebaseValue("senderId")}\"")
    }
    create("foss") {
      dimension = "push"
      applicationIdSuffix = ".foss"
    }
  }

  signingConfigs {
    if (releaseKeystore != null) {
      create("release") {
        storeFile = file(releaseKeystore)
        storePassword = providers.environmentVariable("HERMES_RELEASE_STORE_PASSWORD").get()
        keyAlias = providers.environmentVariable("HERMES_RELEASE_KEY_ALIAS").get()
        // A PKCS12 keystore's key shares the store's password.
        keyPassword = providers.environmentVariable("HERMES_RELEASE_STORE_PASSWORD").get()
      }
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
      enableUnitTestCoverage = true
      // The e2e's stand-in for Tasker (android/faketasker), which only these builds will talk to.
      buildConfigField("String", "FAKE_TASKER", "\"io.github.rashkash103.faketasker\"")
      // Updates from GitHub replace only a release: a debug build isn't signed by the same key.
      buildConfigField("boolean", "UPDATES", "false")
    }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
      buildConfigField("String", "FAKE_TASKER", "\"\"")
      buildConfigField("boolean", "UPDATES", "true")
    }
    // The release build as R8 and resource shrinking leave it, debug-signed and allowed plain HTTP
    // to the emulator's host, so the end-to-end test can run against what ships.
    create("minified") {
      initWith(getByName("release"))
      applicationIdSuffix = ".minified"
      signingConfig = signingConfigs.getByName("debug")
      buildConfigField("String", "FAKE_TASKER", "\"io.github.rashkash103.faketasker\"")
      buildConfigField("boolean", "UPDATES", "false")
      matchingFallbacks += "release"
    }
  }

  // The end-to-end test's own hooks (src/e2e), in the two builds it runs: never in release.
  sourceSets {
    getByName("debug").kotlin.srcDir("src/e2e/kotlin")
    getByName("minified").kotlin.srcDir("src/e2e/kotlin")
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    buildConfig = true
    aidl = false
    shaders = false
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all { it.systemProperty("hermes.contractDir", rootProject.file("../contract").absolutePath) }
    }
    animationsDisabled = true
    // Compose Preview Screenshot Testing: previews in src/screenshotTest are rendered
    // with Layoutlib and compared against src/screenshotTest*/reference.
    screenshotTests.create("screenshotTest") {
      engineVersion = libs.versions.screenshotEngine.get()
      targetVariants.add("fossDebug")
      dependencies {
        implementation(libs.androidx.compose.ui.tooling)
        implementation(libs.screenshot.validation.api)
      }
    }
  }
  packaging {
    // libbash.so is a program, not a library (PhoneDevice): Android runs programs only from the
    // native-library folder, which needs it unpacked there at install.
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
  lint {
    warningsAsErrors = false
    abortOnError = true
    checkDependencies = true
  }
}

kotlin {
  jvmToolchain(21)
  compilerOptions {
    optIn.addAll(
      "androidx.compose.material3.ExperimentalMaterial3Api",
      "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
    )
  }
}

room {
  schemaDirectory("$projectDir/schemas")
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  implementation(libs.androidx.biometric)
  implementation(libs.cron.descriptor)
  implementation(libs.androidx.work.runtime)
  // GPT-Live calls (voice/LiveCall.kt).
  implementation(libs.stream.webrtc)
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.glance.material3)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.process)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  debugImplementation(libs.androidx.compose.ui.tooling)

  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.compose.material3.adaptive.navigation3)
  implementation(libs.androidx.compose.material3.adaptive.nav)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  implementation(libs.hilt.android)
  ksp(libs.hilt.compiler)
  // Hilt 2.61 bundles a kotlin-metadata-jvm that cannot read Kotlin 2.5 metadata.
  ksp(libs.kotlin.metadata.jvm)
  implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)

  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)

  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)
  implementation(libs.androidx.webkit)
  implementation(libs.markdown.renderer.m3)
  implementation(libs.material.kolor)

  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.compose)
  implementation(libs.zxing.core)

  "fcmImplementation"(libs.firebase.messaging)
  "fossImplementation"(libs.unifiedpush.connector)
  // The connector's own WebPush decryptor, checked against the bridge in WebPushVectorTest.
  "testFossImplementation"(libs.tink)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.turbine)
  testImplementation(libs.robolectric)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.test.ext.junit)
  testImplementation(composeBom)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.hilt.android.testing)
  kspAndroidTest(libs.hilt.compiler)
  kspAndroidTest(libs.kotlin.metadata.jvm)
  androidTestImplementation(libs.kotlinx.coroutines.test)
}

// Robolectric loads classes through its own class loader; without this, JaCoCo leaves every
// class a Robolectric test touches out of the coverage report.
tasks.withType<Test>().configureEach {
  extensions.configure<JacocoTaskExtension> {
    isIncludeNoLocationClasses = true
    excludes = listOf("jdk.internal.*")
  }
}
